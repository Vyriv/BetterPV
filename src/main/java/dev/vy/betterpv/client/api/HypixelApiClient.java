package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.SoftDataFailure;
import dev.vy.betterpv.http.VyrivHttp;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;

public final class HypixelApiClient {
	private static final String WORKER_BASE = BetterPvApiEndpoint.base().toString();
	private static final URI MOJANG_PROFILE = URI.create("https://api.mojang.com/users/profiles/minecraft/");
	private static final URI MOJANG_SESSION = URI.create("https://sessionserver.mojang.com/session/minecraft/profile/");
	private static final Duration TIMEOUT = Duration.ofSeconds(12);
	// The API's ten-second upstream budget excludes authentication, SQL and downstream delivery.
	private static final Duration PROFILE_HEADERS_TIMEOUT = Duration.ofSeconds(14);
	private static final Duration PROTECTED_GET_BUDGET = TIMEOUT.plusSeconds(10);
	private static final Duration PROTECTED_GET_RETRY_WINDOW = TIMEOUT.plusSeconds(3);
	private static final Duration PROFILE_BODY_IDLE_TIMEOUT = Duration.ofSeconds(6);
	static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
	private static final Duration UUID_LOOKUP_TIMEOUT = Duration.ofSeconds(5);
	// The server may try two Mojang endpoints before answering from an older entry.
	private static final Duration SERVER_UUID_TIMEOUT = Duration.ofSeconds(8);
	private static final long DISK_UUID_RECHECK_MS = TimeUnit.DAYS.toMillis(1);
	private static final long SPACING_MS = 80L;

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
		.version(Boolean.getBoolean("betterpv.http11") ? HttpClient.Version.HTTP_1_1 : HttpClient.Version.HTTP_2).build();
	private static final ConcurrentHashMap<String, JsonObject> PLAYER_CACHE = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<String, Long> PLAYER_CACHED_AT = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<String, Map<String, String>> SOCIAL_MEDIA_CACHE = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<String, JsonObject> GUILD_CACHE = new ConcurrentHashMap<>();
	private static final ConcurrentHashMap<String, CompletableFuture<Optional<JsonObject>>> PLAYER_IN_FLIGHT =
		new ConcurrentHashMap<>();
	private record ProfileRequest(String uuid, BetterPvSessionAuth.RequestScope scope) {}
	private static final InFlightRequestRegistry<ProfileRequest, ProfileResponse> PROFILE_IN_FLIGHT =
		new InFlightRequestRegistry<>();
	private static final InFlightRequestRegistry<NameRequest, UuidResolution> UUID_IN_FLIGHT = new InFlightRequestRegistry<>();
	private record NameRequest(String name, BetterPvSessionAuth.RequestScope scope) {}
	record ProfileResponse(Optional<JsonObject> payload, String failure) {}
	record UuidResolution(Optional<UuidName> found, boolean unavailable) {}
	/** Mojang names do not change during this client session often enough to justify repeat lookups. */
	private static final ConcurrentHashMap<String, UuidName> UUID_NAME_CACHE = new ConcurrentHashMap<>();
	/** Small pool so museum + election (and other GETs) can overlap while spacing starts. */
	private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4, r -> {
		Thread t = new Thread(r, "BetterPV-HypixelApi");
		t.setDaemon(true);
		return t;
	});
	/** Heavy profile parse (NBT / networth) stays off the HTTP pool. */
	private static final ExecutorService PARSE_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
		Thread t = new Thread(r, "BetterPV-ProfileParse");
		t.setDaemon(true);
		return t;
	});

	/** Shared so auth, resources and /pv calls to api.vyriv.dev reuse one warm connection. */
	public static HttpClient http() {
		return HTTP;
	}

	public static ExecutorService parseExecutor() {
		return PARSE_EXECUTOR;
	}

	public static ExecutorService networkExecutor() {
		return EXECUTOR;
	}

	private static final long ELECTION_TTL_MS = 10L * 60L * 1000L;
	private static volatile CompletableFuture<Optional<JsonObject>> electionFuture;
	private static volatile long electionFetchedAtMillis;

	/** Next allowed request start time. Claimed with CAS so sleep happens off the shared path. */
	private static final AtomicLong NEXT_REQUEST_AT_MILLIS = new AtomicLong();

	private HypixelApiClient() {
	}

	private enum LookupStatus { FOUND, MISSING, FAILED }

	private record NameLookup(LookupStatus status, UuidName found, String source, long ageSeconds, long ms, String detail) {
		static NameLookup failed(long ms, String detail) {
			return new NameLookup(LookupStatus.FAILED, null, null, 0L, ms, detail);
		}

		boolean foundFor(String requested) {
			return this.status == LookupStatus.FOUND && this.found != null && requested.equalsIgnoreCase(this.found.name());
		}

		boolean serverStale() {
			return "stale".equals(this.source);
		}

		String describe() {
			return this.status.name().toLowerCase(Locale.ROOT)
				+ (this.source == null ? "" : "/" + this.source)
				+ (this.detail == null ? "" : "(" + this.detail + ")")
				+ " " + this.ms + "ms";
		}
	}

	static CompletableFuture<UuidResolution> lookupUuid(String name, BetterPvSessionAuth.RequestScope scope) {
		String cleaned = name == null ? "" : name.trim();
		if (cleaned.isBlank()) {
			return CompletableFuture.completedFuture(new UuidResolution(Optional.empty(), false));
		}
		long startedNanos = System.nanoTime();
		UuidName cached = UUID_NAME_CACHE.get(cleaned.toLowerCase(Locale.ROOT));
		if (cached != null) {
			logUuid(cleaned, "memory", startedNanos, "");
			return CompletableFuture.completedFuture(new UuidResolution(Optional.of(cached), false));
		}
		return UUID_IN_FLIGHT.share(new NameRequest(cleaned.toLowerCase(Locale.ROOT), scope), "uuid", () ->
			CompletableFuture.supplyAsync(() -> NameUuidStore.get(cleaned), EXECUTOR).thenCompose(stored -> {
			if (stored != null) {
				logUuid(cleaned, "disk", startedNanos, " savedAgo=" + (System.currentTimeMillis() - stored.savedAtMs()) / 60_000L + "min");
				rememberUuid(stored.value(), -1L);
				if (System.currentTimeMillis() - stored.savedAtMs() > DISK_UUID_RECHECK_MS) {
					recheckDiskUuid(cleaned, stored.value());
				}
				return CompletableFuture.completedFuture(new UuidResolution(Optional.of(stored.value()), false));
			}
			return raceUuidLookups(cleaned, startedNanos, scope);
		})).future();
	}

	// Shared server cache and Mojang race; Mojang is the authority, the server
	// entry wins only when fresh, and an older server entry is used only when
	// Mojang can't answer.
	private static CompletableFuture<UuidResolution> raceUuidLookups(String cleaned, long startedNanos, BetterPvSessionAuth.RequestScope scope) {
		CompletableFuture<NameLookup> server = CompletableFuture
			.supplyAsync(() -> lookupServerUuid(cleaned, false, scope), EXECUTOR)
			.exceptionally(error -> NameLookup.failed(-1L, "error"));
		CompletableFuture<NameLookup> mojang = CompletableFuture
			.supplyAsync(() -> lookupMojangUuid(cleaned), EXECUTOR)
			.exceptionally(error -> NameLookup.failed(-1L, "error"));
		CompletableFuture<UuidResolution> result = new CompletableFuture<>();
		Runnable decide = () -> decideUuid(cleaned, startedNanos, server, mojang, result);
		server.thenRun(decide);
		mojang.thenRun(decide);
		CompletableFuture.allOf(server, mojang).thenRun(() -> {
			if (BetterPvSessionAuth.isCurrent(scope)) reconcileUuid(cleaned, server.join(), mojang.join());
		});
		return result;
	}

	private static void decideUuid(
		String cleaned,
		long startedNanos,
		CompletableFuture<NameLookup> serverFut,
		CompletableFuture<NameLookup> mojangFut,
		CompletableFuture<UuidResolution> result
	) {
		synchronized (result) {
			if (result.isDone()) {
				return;
			}
			NameLookup server = serverFut.getNow(null);
			NameLookup mojang = mojangFut.getNow(null);
			String detail = " server=" + (server == null ? "pending" : server.describe())
				+ " mojang=" + (mojang == null ? "pending" : mojang.describe());
			if (server != null && server.foundFor(cleaned) && !server.serverStale()) {
				rememberUuid(server.found(), System.currentTimeMillis() - server.ageSeconds() * 1000L);
				logUuid(cleaned, "mojang".equals(server.source()) ? "mojang via=server" : "server-cache", startedNanos, detail);
				result.complete(new UuidResolution(Optional.of(server.found()), false));
				return;
			}
			if (mojang == null) {
				return;
			}
			if (mojang.status() == LookupStatus.FOUND) {
				rememberUuid(mojang.found(), System.currentTimeMillis());
				logUuid(cleaned, "mojang", startedNanos, detail);
				result.complete(new UuidResolution(Optional.of(mojang.found()), false));
				return;
			}
			if (mojang.status() == LookupStatus.MISSING) {
				logUuid(cleaned, "not-found", startedNanos, detail);
				result.complete(new UuidResolution(Optional.empty(), false));
				return;
			}
			if (server == null) {
				return;
			}
			if (server.foundFor(cleaned)) {
				// Not remembered: a fallback must not be extended into the caches.
				logUuid(cleaned, "stale-fallback", startedNanos, detail + " age=" + server.ageSeconds() + "s");
				result.complete(new UuidResolution(Optional.of(server.found()), false));
				return;
			}
			logUuid(cleaned, "unavailable", startedNanos, detail);
			result.complete(new UuidResolution(Optional.empty(), true));
		}
	}

	// Runs once both sides answered. A Mojang answer that contradicts the server
	// makes the server re-check Mojang itself; clients never write mappings.
	private static void reconcileUuid(String cleaned, NameLookup server, NameLookup mojang) {
		if (mojang.status() == LookupStatus.FOUND) {
			rememberUuid(mojang.found(), System.currentTimeMillis());
			boolean serverCurrent = server.foundFor(cleaned) && !server.serverStale()
				&& server.found().uuid().equals(mojang.found().uuid());
			if (!serverCurrent && server.status() != LookupStatus.FAILED) {
				BetterPV.LOGGER.info("[PV timing] {} uuid server out of date ({}), asking it to re-check", cleaned, server.describe());
				refreshServerUuid(cleaned);
			}
		} else if (mojang.status() == LookupStatus.MISSING) {
			forgetUuid(cleaned);
			if (server.status() == LookupStatus.FOUND) {
				BetterPV.LOGGER.info("[PV timing] {} uuid gone on Mojang but server had it, asking it to re-check", cleaned);
				refreshServerUuid(cleaned);
			}
		}
	}

	// Disk entries are served straight away; older ones are confirmed in the
	// background so a rename is dropped by the next /pv.
	private static void recheckDiskUuid(String cleaned, UuidName stored) {
		CompletableFuture.supplyAsync(() -> lookupMojangUuid(cleaned), EXECUTOR).thenAccept(mojang -> {
			if (mojang.status() == LookupStatus.FOUND) {
				if (!mojang.found().uuid().equals(stored.uuid())) {
					BetterPV.LOGGER.warn("[PV timing] {} uuid disk entry was out of date, replaced", cleaned);
					refreshServerUuid(cleaned);
				}
				rememberUuid(mojang.found(), System.currentTimeMillis());
			} else if (mojang.status() == LookupStatus.MISSING) {
				BetterPV.LOGGER.warn("[PV timing] {} uuid disk entry no longer exists on Mojang, dropped", cleaned);
				forgetUuid(cleaned);
				refreshServerUuid(cleaned);
			}
		});
	}

	private static void refreshServerUuid(String cleaned) {
		CompletableFuture.runAsync(() -> lookupServerUuid(cleaned, true), EXECUTOR);
	}

	// savedAtMs < 0 keeps the existing disk entry untouched.
	private static void rememberUuid(UuidName uuidName, long savedAtMs) {
		String key = uuidName.name().toLowerCase(Locale.ROOT);
		UUID_NAME_CACHE.put(key, uuidName);
		UUID_NAME_CACHE.entrySet().removeIf(e -> e.getValue().uuid().equals(uuidName.uuid()) && !e.getKey().equals(key));
		if (savedAtMs >= 0L) {
			NameUuidStore.put(uuidName.name(), uuidName.uuid(), uuidName.name(), savedAtMs);
		}
	}

	private static void forgetUuid(String cleaned) {
		UUID_NAME_CACHE.remove(cleaned.toLowerCase(Locale.ROOT));
		NameUuidStore.forget(cleaned);
	}

	private static void logUuid(String name, String source, long startedNanos, String detail) {
		BetterPV.LOGGER.info("[PV timing] {} uuid {} {}ms{}", name, source, (System.nanoTime() - startedNanos) / 1_000_000L, detail);
	}

	private static NameLookup lookupMojangUuid(String cleaned) {
		long startedNanos = System.nanoTime();
		try {
			HttpRequest request = HttpRequest.newBuilder(
				MOJANG_PROFILE.resolve(URLEncoder.encode(cleaned, StandardCharsets.UTF_8))
			).timeout(UUID_LOOKUP_TIMEOUT).GET().build();
			HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
			long ms = (System.nanoTime() - startedNanos) / 1_000_000L;
			if (response.statusCode() == 404 || response.statusCode() == 204) {
				return new NameLookup(LookupStatus.MISSING, null, null, 0L, ms, null);
			}
			if (response.statusCode() != 200 || response.body() == null || response.body().isBlank()) {
				return NameLookup.failed(ms, "status " + response.statusCode());
			}
			JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
			UUID uuid = parseUndashedUuid(root.has("id") ? root.get("id").getAsString() : null);
			String resolved = root.has("name") ? root.get("name").getAsString() : null;
			if (uuid == null || resolved == null || !cleaned.equalsIgnoreCase(resolved)) {
				return NameLookup.failed(ms, "malformed");
			}
			return new NameLookup(LookupStatus.FOUND, new UuidName(uuid, resolved), null, 0L, ms, null);
		} catch (IOException | InterruptedException exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			BetterPV.LOGGER.warn("Mojang UUID lookup failed for {}: {}", cleaned, exception.toString());
			return NameLookup.failed((System.nanoTime() - startedNanos) / 1_000_000L, exception.getClass().getSimpleName());
		} catch (RuntimeException exception) {
			BetterPV.LOGGER.warn("Mojang UUID lookup parse failed for {}", cleaned, exception);
			return NameLookup.failed((System.nanoTime() - startedNanos) / 1_000_000L, "parse");
		}
	}

	private static NameLookup lookupServerUuid(String cleaned, boolean refresh) {
		return lookupServerUuid(cleaned, refresh, BetterPvSessionAuth.requestScope());
	}

	private static NameLookup lookupServerUuid(String cleaned, boolean refresh, BetterPvSessionAuth.RequestScope scope) {
		long startedNanos = System.nanoTime();
		try {
			String url = WORKER_BASE + uuidLookupPath(cleaned)
				+ (refresh ? "?refresh=1" : "");
			URI uri = URI.create(url);
			HttpResponse<String> response = ProtectedGet.send(uri, SERVER_UUID_TIMEOUT, scope, !refresh);
			long ms = (System.nanoTime() - startedNanos) / 1_000_000L;
			if (response.statusCode() == 404) {
				return new NameLookup(LookupStatus.MISSING, null, null, 0L, ms, null);
			}
			if (response.statusCode() != 200 || response.body() == null) {
				return NameLookup.failed(ms, "status " + response.statusCode());
			}
			JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
			UUID uuid = parseUndashedUuid(root.has("uuid") ? root.get("uuid").getAsString() : null);
			String resolved = root.has("name") ? root.get("name").getAsString() : null;
			String source = root.has("source") ? root.get("source").getAsString() : "cache";
			long age = root.has("age") && root.get("age").isJsonPrimitive() ? root.get("age").getAsLong() : 0L;
			if (uuid == null || resolved == null) {
				return NameLookup.failed(ms, "malformed");
			}
			return new NameLookup(LookupStatus.FOUND, new UuidName(uuid, resolved), source, Math.max(0L, age), ms, null);
		} catch (IOException | InterruptedException exception) {
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return NameLookup.failed((System.nanoTime() - startedNanos) / 1_000_000L, exception.getClass().getSimpleName());
		} catch (RuntimeException exception) {
			BetterPV.LOGGER.warn("Server UUID lookup parse failed for {}", cleaned, exception);
			return NameLookup.failed((System.nanoTime() - startedNanos) / 1_000_000L, "parse");
		}
	}

	public static CompletableFuture<Optional<UuidName>> resolveName(UUID uuid) {
		if (uuid == null) {
			return CompletableFuture.completedFuture(Optional.empty());
		}
		String id = undashed(uuid);
		return CompletableFuture.supplyAsync(() -> {
			try {
				HttpRequest request = HttpRequest.newBuilder(MOJANG_SESSION.resolve(id))
					.timeout(TIMEOUT)
					.GET()
					.build();
				HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
				if (response.statusCode() < 200 || response.statusCode() >= 300 || response.body() == null || response.body().isBlank()) {
					return Optional.<UuidName>empty();
				}
				JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
				String resolved = root.has("name") ? root.get("name").getAsString() : null;
				if (resolved == null || resolved.isBlank()) {
					return Optional.empty();
				}
				UuidName uuidName = new UuidName(uuid, resolved);
				rememberUuid(uuidName, -1L);
				NameUuidStore.forgetOtherNames(uuid, resolved);
				return Optional.of(uuidName);
			} catch (IOException | InterruptedException exception) {
				BetterPV.LOGGER.debug("Mojang name lookup failed for {}", id, exception);
				if (exception instanceof InterruptedException) {
					Thread.currentThread().interrupt();
				}
				return Optional.empty();
			} catch (RuntimeException exception) {
				if (!SoftDataFailure.isSoft(exception)) {
					throw exception;
				}
				BetterPV.LOGGER.debug("Mojang name lookup parse failed for {}", id, exception);
				return Optional.empty();
			}
		}, EXECUTOR);
	}

	static String uuidLookupPath(String player) {
		return "/hypixel/uuid/" + URLEncoder.encode(player, StandardCharsets.UTF_8);
	}

	static String profilePath(String undashedUuid) {
		return "/hypixel/skyblock/profiles/" + undashedUuid;
	}

	static Optional<String> reportAuthFailure(BetterPvSessionAuth.RequestScope scope, String path, long startedNanos) {
		return BetterPvSessionAuth.reportFailure(scope, URI.create(WORKER_BASE + path), startedNanos, false);
	}

	static CompletableFuture<ProfileResponse> loadSkyblockProfiles(UUID uuid, String correlationId, BetterPvSessionAuth.RequestScope scope) {
		String id = undashed(uuid);
		String correlation = validCorrelationId(correlationId);
		long queuedNanos = System.nanoTime();
		InFlightRequestRegistry.Shared<ProfileResponse> shared = PROFILE_IN_FLIGHT.share(
			new ProfileRequest(id, scope),
			correlation,
			() -> CompletableFuture.supplyAsync(() -> {
				long taskStartedNanos = System.nanoTime();
				waitForSlot();
				ProfileFailure problem = new ProfileFailure();
				Optional<JsonObject> body = getJson(WORKER_BASE + profilePath(id), true, true,
					new RequestTiming(correlation, queuedNanos, taskStartedNanos, 1, problem), true, scope, null);
				return new ProfileResponse(body, problem.message);
			}, EXECUTOR)
		);
		if (shared.reused()) {
			BetterPV.LOGGER.info(
				"[PV timing] event=profile_request_deduplicated correlation_id={} active_correlation_id={} player_uuid={}",
				correlation,
				shared.correlationId(),
				id
			);
		}
		return shared.future();
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockMuseum(UUID uuid) {
		return skyblockMuseum(uuid, null);
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockMuseum(UUID uuid, String profileId) {
		String id = undashed(uuid);
		String workerUrl = WORKER_BASE + "/hypixel/skyblock/museum/" + id;
		if (profileId != null && !profileId.isBlank()) {
			String profile = profileId.trim().replace("-", "").toLowerCase(Locale.ROOT);
			String encoded = URLEncoder.encode(profile, StandardCharsets.UTF_8);
			workerUrl += "?profile=" + encoded;
		}
		String finalWorkerUrl = workerUrl;
		return CompletableFuture.supplyAsync(
			() -> fetchVyrivApi(finalWorkerUrl, "skyblock/museum"),
			EXECUTOR
		);
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockAuction(UUID uuid) {
		String id = undashed(uuid);
		return CompletableFuture.supplyAsync(
			() -> fetchVyrivApi(
				WORKER_BASE + "/hypixel/skyblock/auction/" + id,
				"skyblock/auction"
			),
			EXECUTOR
		);
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockGarden(String profileId) {
		if (profileId == null || profileId.isBlank()) {
			return CompletableFuture.completedFuture(Optional.empty());
		}
		String id = profileId.trim().replace("-", "").toLowerCase(Locale.ROOT);
		String encoded = URLEncoder.encode(id, StandardCharsets.UTF_8);
		return CompletableFuture.supplyAsync(
			() -> {
				Optional<JsonObject> root = fetchVyrivApi(
					WORKER_BASE + "/hypixel/skyblock/garden/" + encoded,
					"skyblock/garden"
				);
				if (root.isEmpty()) {
					return Optional.empty();
				}
				JsonObject body = root.get();
				if (body.has("garden") && body.get("garden").isJsonObject()) {
					return Optional.of(body.getAsJsonObject("garden"));
				}
				return Optional.of(body);
			},
			EXECUTOR
		);
	}

	public static CompletableFuture<Optional<JsonObject>> player(UUID uuid) {
		return player(uuid, Long.MAX_VALUE);
	}

	/** Refetches when the cached player is older than {@code maxAgeMs} (lastLogin/lastLogout go stale). */
	public static CompletableFuture<Optional<JsonObject>> player(UUID uuid, long maxAgeMs) {
		String id = undashed(uuid);
		JsonObject cached = PLAYER_CACHE.get(id);
		if (cached != null && System.currentTimeMillis() - PLAYER_CACHED_AT.getOrDefault(id, 0L) <= maxAgeMs) {
			return CompletableFuture.completedFuture(Optional.of(cached));
		}
		// Home and Collections both ask for the viewed player at once; share one request.
		CompletableFuture<Optional<JsonObject>> created = new CompletableFuture<>();
		CompletableFuture<Optional<JsonObject>> existing = PLAYER_IN_FLIGHT.putIfAbsent(id, created);
		if (existing != null) {
			return existing;
		}
		CompletableFuture.supplyAsync(
			() -> {
				Optional<JsonObject> root = fetchVyrivApi(
					WORKER_BASE + "/hypixel/player/" + id,
					"player"
				);
				if (root.isEmpty()) {
					return Optional.<JsonObject>empty();
				}
				JsonObject body = root.get();
				JsonObject player = body.has("player") && body.get("player").isJsonObject()
					? body.getAsJsonObject("player")
					: body;
				PLAYER_CACHE.put(id, player);
				PLAYER_CACHED_AT.put(id, System.currentTimeMillis());
				return Optional.of(player);
			},
			EXECUTOR
		).whenComplete((value, error) -> {
			PLAYER_IN_FLIGHT.remove(id, created);
			if (error != null) {
				created.completeExceptionally(error);
			} else {
				created.complete(value);
			}
		});
		return created;
	}

	public static CompletableFuture<Optional<JsonObject>> guild(UUID uuid) {
		String id = undashed(uuid);
		JsonObject cached = GUILD_CACHE.get(id);
		if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
		return CompletableFuture.supplyAsync(
			() -> {
				Optional<JsonObject> result = fetchVyrivApi(WORKER_BASE + "/hypixel/guild/" + id, "guild");
				result.ifPresent(value -> GUILD_CACHE.put(id, value));
				return result;
			},
			EXECUTOR
		);
	}

	/** Loaded only on click; uses the authenticated player route without the automatic player cache. */
	public static CompletableFuture<Optional<Map<String, String>>> socialMedia(UUID uuid) {
		String id = undashed(uuid);
		Map<String, String> cached = SOCIAL_MEDIA_CACHE.get(id);
		if (cached != null) return CompletableFuture.completedFuture(Optional.of(cached));
		return CompletableFuture.supplyAsync(() -> {
			Optional<JsonObject> root = fetchVyrivApi(WORKER_BASE + "/hypixel/player/" + id, "social-media");
			if (root.isEmpty()) return Optional.<Map<String, String>>empty();
			Map<String, String> stable = parseSocialMedia(root.get());
			SOCIAL_MEDIA_CACHE.put(id, stable);
			return Optional.of(stable);
		}, EXECUTOR);
	}

	static Map<String, String> parseSocialMedia(JsonObject root) {
		JsonObject player = root.has("player") && root.get("player").isJsonObject()
			? root.getAsJsonObject("player") : root;
		JsonObject social = player.has("socialMedia") && player.get("socialMedia").isJsonObject()
			? player.getAsJsonObject("socialMedia") : null;
		JsonObject links = social != null && social.has("links") && social.get("links").isJsonObject()
			? social.getAsJsonObject("links") : null;
		Map<String, String> result = new LinkedHashMap<>();
		if (links != null) links.entrySet().forEach(entry -> {
			if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isString()) {
				String value = entry.getValue().getAsString().trim();
				if (!value.isBlank()) result.put(entry.getKey(), value);
			}
		});
		return Collections.unmodifiableMap(result);
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockElection() {
		// Global data; reuse it across /pv opens and profile switches unless the last fetch failed.
		long now = System.currentTimeMillis();
		CompletableFuture<Optional<JsonObject>> cached = electionFuture;
		if (cached != null && now - electionFetchedAtMillis < ELECTION_TTL_MS && !failed(cached)) {
			return cached;
		}
		CompletableFuture<Optional<JsonObject>> next = CompletableFuture.supplyAsync(() -> {
			waitForSlot();
			return getJson(WORKER_BASE + "/hypixel/resources/skyblock/election");
		}, EXECUTOR);
		electionFuture = next;
		electionFetchedAtMillis = now;
		return next;
	}

	/** True when a finished lookup failed or came back empty, so callers should retry. */
	public static boolean failed(CompletableFuture<? extends Optional<?>> future) {
		if (future == null || !future.isDone()) {
			return false;
		}
		if (future.isCompletedExceptionally()) {
			return true;
		}
		Optional<?> value = future.join();
		return value == null || value.isEmpty();
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockBingoResources() {
		return CompletableFuture.supplyAsync(() -> {
			waitForSlot();
			return getJson(WORKER_BASE + "/hypixel/resources/skyblock/bingo");
		}, EXECUTOR);
	}

	public static CompletableFuture<Optional<JsonObject>> skyblockBingo(UUID uuid) {
		String id = undashed(uuid);
		return CompletableFuture.supplyAsync(
			() -> fetchVyrivApi(
				WORKER_BASE + "/hypixel/skyblock/bingo/" + id,
				"skyblock/bingo"
			),
			EXECUTOR
		);
	}

	private static Optional<JsonObject> fetchVyrivApi(String workerUrl, String routeName) {
		long now = System.nanoTime();
		return fetchVyrivApi(workerUrl, routeName, new RequestTiming(UUID.randomUUID().toString(), now, now));
	}

	private static Optional<JsonObject> fetchVyrivApi(String workerUrl, String routeName, RequestTiming timing) {
		waitForSlot();
		Optional<JsonObject> viaWorker = getJson(workerUrl, true, true, timing);
		if (viaWorker.isPresent()) {
			return viaWorker;
		}
		BetterPV.LOGGER.warn("Vyriv Hypixel API unavailable for {}", routeName);
		return Optional.empty();
	}

	private static Optional<JsonObject> getJson(String url) {
		long now = System.nanoTime();
		return getJson(url, true, true, new RequestTiming(UUID.randomUUID().toString(), now, now));
	}

	private static Optional<JsonObject> getJson(
		String url,
		boolean allowReauth,
		boolean allowStreamRetry,
		RequestTiming timing
	) {
		boolean needsProxyAuth = url.startsWith(WORKER_BASE) && url.contains("/hypixel/");
		var scope = needsProxyAuth ? BetterPvSessionAuth.requestScope() : null;
		return getJson(url, allowReauth, allowStreamRetry, timing, needsProxyAuth, scope, null);
	}

	private static Optional<JsonObject> getJson(String url, boolean allowReauth, boolean allowTransportRetry,
		RequestTiming timing, boolean needsProxyAuth, BetterPvSessionAuth.RequestScope scope, ProtectedGet.Budget budget) {
		try {
			boolean retry = budget != null;
			if (retry && !budget.canRetryAfter(0L)) return Optional.empty();
			long rateLimit = needsProxyAuth ? BetterPvSessionAuth.resourceRateLimitMillis(scope) : 0L;
			if (rateLimit > 0L) {
				if (timing.problem() != null) timing.problem().message = ProtectedGet.rateLimitMessage(rateLimit);
				return Optional.empty();
			}
			URI uri = URI.create(url);
			boolean profile = uri.getPath().startsWith("/hypixel/skyblock/profiles/");
			Duration headerTimeout = profile ? PROFILE_HEADERS_TIMEOUT : TIMEOUT;
			HttpRequest.Builder builder = (url.startsWith(WORKER_BASE + "/")
				? VyrivHttp.request(uri) : HttpRequest.newBuilder(uri)).GET();
			if (needsProxyAuth && !BetterPvSessionAuth.applyAuthHeaders(builder, uri, scope, budget, timing.correlationId())) {
				BetterPV.LOGGER.warn(
					"Hypixel GET {} skipped: {}",
					url,
					BetterPvSessionAuth.reportFailure(scope, uri, timing.taskStartedNanos(), true).orElse("missing BetterPV credentials")
				);
				return Optional.empty();
			}
			if (needsProxyAuth) {
				builder.header("Accept-Encoding", "gzip");
				ProtectedGetTrace.configure(builder);
			}
			if (retry && !budget.canRetryAfter(0L)) return Optional.empty();
			builder.timeout(retry ? budget.attemptTimeout(headerTimeout) : headerTimeout);
			if (needsProxyAuth && !retry) {
				budget = new ProtectedGet.Budget(PROTECTED_GET_BUDGET,
					profile ? PROTECTED_GET_BUDGET : PROTECTED_GET_RETRY_WINDOW, System::nanoTime);
			}
			long startedNanos = System.nanoTime();
			HttpRequest request = builder.build();
			HttpResponse<InputStream> response;
			try {
				response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
			} catch (IOException exception) {
				if (needsProxyAuth) ProtectedGetTrace.failure(request, timing.attempt(), startedNanos, "awaiting_headers", exception);
				if (allowTransportRetry && budget != null
					&& (profile ? ProtectedGet.retryableProfileTransport(exception) : ProtectedGet.retryableTransport(exception))
					&& budget.waitForRetry(scope, 0L)) {
					return getJson(url, allowReauth, false, timing.retry(), needsProxyAuth, scope, budget);
				}
				throw exception;
			}
			long headersNanos = System.nanoTime();
			boolean streamed = "1".equals(response.headers().firstValue("x-hypixel-stream").orElse(""));
			byte[] bytes;
			BodyReadTiming bodyRead = new BodyReadTiming(response.body(), headersNanos);
			try (bodyRead) {
				if (profile && response.statusCode() == 200) {
					checkAdvertisedSize(response, "Content-Length");
					checkAdvertisedSize(response, "X-Hypixel-Response-Bytes");
				}
				bytes = budget == null ? readResponseBytes(bodyRead, MAX_RESPONSE_BYTES)
					: BodyDeadline.readAllBytes(bodyRead, budget.remainingNanos(retry), profile);
				if (profile && response.statusCode() == 200) {
					checkResponseLength(response, "Content-Length", bytes.length);
					if (bytes.length == 0) throw new IOException("Empty profile response");
				}
			} catch (IOException exception) {
				if (needsProxyAuth) ProtectedGetTrace.failure(request, timing.attempt(), startedNanos, "reading_body", exception);
				logTiming(url, response, bodyRead.bytesRead(), timing, startedNanos, headersNanos, System.nanoTime(), 0L, 0L, bodyRead);
				if (needsProxyAuth && response.statusCode() == 426) {
					BetterPvSessionAuth.handleResourceFailure(scope, response, "",
						TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos), timing.attempt());
					return Optional.empty();
				}
				if ((streamed || profile && response.statusCode() == 200) && allowTransportRetry && budget != null
					&& (profile ? ProtectedGet.retryableProfileTransport(exception) : ProtectedGet.retryableTransport(exception))
					&& budget.waitForRetry(scope, 0L)) {
					BetterPV.LOGGER.warn("Hypixel GET {} body interrupted, retrying once", url);
					return getJson(url, allowReauth, false, timing.retry(), needsProxyAuth, scope, budget);
				}
				throw exception;
			}
			long bodyNanos = System.nanoTime();
			if (needsProxyAuth && !BetterPvSessionAuth.isCurrent(scope)) return Optional.empty();
			if (response.statusCode() == 401 && needsProxyAuth) {
				logTiming(url, response, bytes.length, timing, startedNanos, headersNanos, bodyNanos, 0L, 0L, bodyRead);
				String responseBody = new String(bytes, StandardCharsets.UTF_8);
				boolean recoverable = ProtectedGet.recoverUnauthorized(scope, response, responseBody,
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos), timing.attempt());
				if (allowReauth && recoverable && budget.canRetryAfter(0L)) {
					return getJson(url, false, allowTransportRetry, timing.retry(), needsProxyAuth, scope, budget);
				}
				if (timing.problem() != null && BetterPvSessionAuth.resourceAuthFailure(response,
					SessionAuthPolicy.responseCause(401, responseBody)) == BetterPvSessionAuth.Failure.NONE) {
					timing.problem().message = "Profile request rejected (HTTP 401)";
				}
				BetterPV.LOGGER.warn("Hypixel GET {} unauthorized", url);
				return Optional.empty();
			}
			if (needsProxyAuth && ProtectedGet.isTransient(response.statusCode())) {
				logTiming(url, response, bytes.length, timing, startedNanos, headersNanos, bodyNanos, 0L, 0L, bodyRead);
				String responseBody = new String(bytes, StandardCharsets.UTF_8);
				if (profile && response.statusCode() == 502 && profileSizeFailure(responseBody)) {
					if (timing.problem() != null) timing.problem().message = "Profile response exceeded the size limit";
					return Optional.empty();
				}
				long retryAfter = ProtectedGet.retryAfterMillis(response);
				if (allowTransportRetry && !ProtectedGet.localRateLimit(response) && budget.waitForRetry(scope, retryAfter)) {
					return getJson(url, allowReauth, false, timing.retry(), needsProxyAuth, scope, budget);
				}
				BetterPvSessionAuth.handleResourceFailure(scope, response, responseBody,
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos), timing.attempt());
				var authFailure = BetterPvSessionAuth.resourceAuthFailure(response,
					SessionAuthPolicy.responseCause(response.statusCode(), responseBody));
				if (timing.problem() != null && (authFailure == BetterPvSessionAuth.Failure.NONE
					|| authFailure == BetterPvSessionAuth.Failure.RESOURCE_RATE_LIMITED)) timing.problem().message = response.statusCode() == 429
					? ProtectedGet.rateLimitMessage(retryAfter) : "Profile service unavailable (HTTP " + response.statusCode() + ")";
				return Optional.empty();
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300 || bytes.length == 0) {
				String blocked = needsProxyAuth && response.statusCode() == 403
					? VyrivHttp.reportRestriction(403, new String(bytes, StandardCharsets.UTF_8)) : null;
				if (blocked != null && timing.problem() != null) timing.problem().message = blocked;
				if (needsProxyAuth && (response.statusCode() == 403 || response.statusCode() == 426)) {
					BetterPvSessionAuth.handleResourceFailure(scope, response, new String(bytes, StandardCharsets.UTF_8),
						TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos), timing.attempt());
				}
				logTiming(url, response, bytes.length, timing, startedNanos, headersNanos, bodyNanos, 0L, 0L, bodyRead);
				if (blocked == null && needsProxyAuth && timing.problem() != null && response.statusCode() >= 400
					&& BetterPvSessionAuth.resourceAuthFailure(response, SessionAuthPolicy.responseCause(response.statusCode(),
						new String(bytes, StandardCharsets.UTF_8))) == BetterPvSessionAuth.Failure.NONE) {
					timing.problem().message = "Profile request failed (HTTP " + response.statusCode() + ")";
				}
				if (blocked == null) BetterPV.LOGGER.warn("Hypixel GET {} failed status={}", url, response.statusCode());
				return Optional.empty();
			}
			JsonElement element;
			long parseStartedNanos = System.nanoTime();
			long gzipNanos = 0L;
			try {
				InputStream body = new ByteArrayInputStream(bytes);
				if (response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip")) {
					long gzipStartedNanos = System.nanoTime();
					body = new GZIPInputStream(body, 64 * 1024);
					gzipNanos = System.nanoTime() - gzipStartedNanos;
				}
				TimedInputStream timedBody = new TimedInputStream(body, MAX_RESPONSE_BYTES);
				try (Reader reader = new InputStreamReader(timedBody, StandardCharsets.UTF_8)) {
					element = JsonParser.parseReader(reader);
					if (profile) {
						// Consume the complete gzip trailer and verify the decoded representation.
						reader.transferTo(java.io.Writer.nullWriter());
						bodyRead.decodedBytes = MAX_RESPONSE_BYTES - timedBody.remaining;
						checkResponseLength(response, "X-Hypixel-Response-Bytes", bodyRead.decodedBytes);
						if (!element.isJsonObject()) throw new IOException("Invalid profile response root");
					}
				}
				if (body instanceof GZIPInputStream) {
					gzipNanos += timedBody.readNanos();
				}
			} catch (IOException | JsonParseException exception) {
				long parseNanos = System.nanoTime() - parseStartedNanos;
				logTiming(url, response, bytes.length, timing, startedNanos, headersNanos, bodyNanos, gzipNanos, Math.max(0L, parseNanos - gzipNanos), bodyRead);
				if (exception.getCause() instanceof ResponseTooLarge tooLarge) throw tooLarge;
				if (profile && needsProxyAuth) ProtectedGetTrace.failure(request, timing.attempt(), startedNanos,
					"decoding_body", exception instanceof IOException io ? io : new IOException("Invalid profile JSON"));
				if (!(exception instanceof ResponseTooLarge) && (streamed || profile) && allowTransportRetry
					&& budget != null && budget.waitForRetry(scope, 0L)) {
					BetterPV.LOGGER.warn("Hypixel GET {} incomplete ({}), retrying once", url, exception.getClass().getSimpleName());
					return getJson(url, allowReauth, false, timing.retry(), needsProxyAuth, scope, budget);
				}
				if (profile && exception instanceof JsonParseException) throw new IOException("Invalid profile response");
				throw exception;
			}
			long parseNanos = System.nanoTime() - parseStartedNanos;
			logTiming(url, response, bytes.length, timing, startedNanos, headersNanos, bodyNanos, gzipNanos, Math.max(0L, parseNanos - gzipNanos), bodyRead);
			if (!element.isJsonObject()) {
				return Optional.empty();
			}
			JsonObject root = element.getAsJsonObject();
			if (root.has("success") && root.get("success").isJsonPrimitive() && !root.get("success").getAsBoolean()) {
				return Optional.empty();
			}
			if (needsProxyAuth) BetterPvSessionAuth.handleResourceSuccess(scope, response.request(), startedNanos);
			return !needsProxyAuth || BetterPvSessionAuth.isCurrent(scope) ? Optional.of(root) : Optional.empty();
		} catch (IOException | InterruptedException exception) {
			BetterPV.LOGGER.warn("Hypixel GET {} failed", url, exception);
			if (timing.problem() != null) timing.problem().message = exception instanceof java.net.http.HttpTimeoutException
				? "Profile request timed out" : exception instanceof ResponseTooLarge
					? "Profile response exceeded the size limit" : "Profile response was interrupted";
			if (exception instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return Optional.empty();
		}
	}

	static byte[] readResponseBytes(InputStream body, int limit) throws IOException {
		byte[] bytes = body.readNBytes(limit + 1);
		if (bytes.length > limit) throw new ResponseTooLarge();
		return bytes;
	}

	private static void checkAdvertisedSize(HttpResponse<?> response, String header) throws IOException {
		long size = advertisedLength(response, header);
		if (size > MAX_RESPONSE_BYTES) throw new ResponseTooLarge();
	}

	private static void checkResponseLength(HttpResponse<?> response, String header, int received) throws IOException {
		long size = advertisedLength(response, header);
		if (size >= 0 && size != received) throw new IOException("Incomplete profile response (" + header + ")");
	}

	private static long advertisedLength(HttpResponse<?> response, String header) throws IOException {
		try {
			return response.headers().firstValueAsLong(header).orElse(-1L);
		} catch (NumberFormatException invalid) {
			throw new IOException("Invalid response length (" + header + ")");
		}
	}

	private static boolean profileSizeFailure(String body) {
		try {
			JsonObject parsed = JsonParser.parseString(body).getAsJsonObject();
			return parsed.has("cause") && "hypixel_response_too_large".equals(parsed.get("cause").getAsString());
		} catch (RuntimeException invalid) {
			return false;
		}
	}

	static final class ResponseTooLarge extends IOException {
		ResponseTooLarge() { super("Response exceeds its size limit"); }
	}

	private static final class BodyDeadline {
		private static final ScheduledThreadPoolExecutor EXECUTOR = new ScheduledThreadPoolExecutor(1, task -> {
			Thread thread = new Thread(task, "BetterPV-ProtectedGetDeadline");
			thread.setDaemon(true);
			return thread;
		});

		static {
			EXECUTOR.setRemoveOnCancelPolicy(true);
		}

		static byte[] readAllBytes(BodyReadTiming body, long remainingNanos, boolean profile) throws IOException {
			var expired = new java.util.concurrent.atomic.AtomicReference<String>();
			java.util.function.Consumer<String> expire = reason -> {
				if (!expired.compareAndSet(null, reason)) return;
				try {
					body.close();
				} catch (IOException ignored) {
					// The reader handles the interrupted transfer.
				}
			};
			ScheduledFuture<?> timeout = EXECUTOR.schedule(() -> expire.accept("Response body deadline exceeded"),
				remainingNanos, TimeUnit.NANOSECONDS);
			ScheduledFuture<?> idle = profile ? EXECUTOR.scheduleWithFixedDelay(() -> {
				if (System.nanoTime() - body.lastProgressNanos >= PROFILE_BODY_IDLE_TIMEOUT.toNanos()) {
					expire.accept("Profile response body stalled");
				}
			}, 1L, 1L, TimeUnit.SECONDS) : null;
			try {
				byte[] bytes = readResponseBytes(body, MAX_RESPONSE_BYTES);
				if (expired.get() != null) throw new java.net.http.HttpTimeoutException(expired.get());
				return bytes;
			} catch (IOException interrupted) {
				if (expired.get() != null && !(interrupted instanceof java.net.http.HttpTimeoutException)) {
					throw new java.net.http.HttpTimeoutException(expired.get());
				}
				throw interrupted;
			} finally {
				timeout.cancel(false);
				if (idle != null) idle.cancel(false);
			}
		}
	}

	private static void logTiming(
		String url,
		HttpResponse<?> response,
		int bytes,
		RequestTiming timing,
		long startedNanos,
		long headersNanos,
		long bodyNanos,
		long gzipNanos,
		long jsonNanos,
		BodyReadTiming bodyRead
	) {
		long completedNanos = System.nanoTime();
		String path = url.startsWith(WORKER_BASE) ? url.substring(WORKER_BASE.length()) : url;
		BetterPV.LOGGER.info(
			"[PV timing] event=http_complete correlation_id={} server_request_id={} path={} attempt={} queue_ms={} admission_ms={} headers_ms={} body_ms={} first_body_byte_ms={} max_read_wait_ms={} read_calls={} http_version={} content_length={} transfer_encoding={} gzip_ms={} json_ms={} total_ms={} stream={} status={} bytes={} decoded_bytes={} encoding={} cache={} compression={} server=[{}] upstream=[bytes={} enc={} prevAge={} {}] arrival=[{}]",
			timing.correlationId(),
			ProtectedGet.serverRequestId(response),
			path,
			timing.attempt(),
			millis(timing.taskStartedNanos() - timing.queuedNanos()),
			millis(startedNanos - timing.taskStartedNanos()),
			millis(headersNanos - startedNanos),
			millis(bodyNanos - headersNanos),
			bodyRead.firstByteMillis(),
			bodyRead.maxReadWaitMillis(),
			bodyRead.readCalls(),
			response.version(),
			response.headers().firstValue("Content-Length").orElse("-"),
			response.headers().firstValue("Transfer-Encoding").orElse("-"),
			millis(gzipNanos),
			millis(jsonNanos),
			millis(completedNanos - timing.queuedNanos()),
			response.headers().firstValue("x-hypixel-stream").orElse("0"),
			response.statusCode(),
			bytes,
			bodyRead.decodedBytes,
			response.headers().firstValue("Content-Encoding").orElse("none"),
			response.headers().firstValue("x-hypixel-cache").orElse("-"),
			response.headers().firstValue("x-hypixel-compression").orElse("-"),
			response.headers().firstValue("server-timing").orElse(""),
			response.headers().firstValue("x-hypixel-upstream-bytes").orElse("-"),
			response.headers().firstValue("x-hypixel-upstream-encoding").orElse("-"),
			response.headers().firstValue("x-hypixel-prev-age").orElse("-"),
			response.headers().firstValue("x-hypixel-shape").orElse(""),
			response.headers().firstValue("x-hypixel-arrival").orElse("")
		);
	}

	private static long millis(long nanos) {
		return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(nanos));
	}

	private static String validCorrelationId(String value) {
		if (value != null && value.matches("[A-Za-z0-9._:-]{1,80}")) {
			return value;
		}
		return UUID.randomUUID().toString();
	}

	private static final class ProfileFailure {
		private String message = "Profiles request failed";
	}

	private record RequestTiming(String correlationId, long queuedNanos, long taskStartedNanos, int attempt, ProfileFailure problem) {
		private RequestTiming(String correlationId, long queuedNanos, long taskStartedNanos) {
			this(correlationId, queuedNanos, taskStartedNanos, 1, null);
		}

		private RequestTiming retry() {
			long now = System.nanoTime();
			return new RequestTiming(correlationId, now, now, attempt + 1, problem);
		}
	}

	static final class BodyReadTiming extends InputStream {
		private final InputStream delegate;
		private final long headersNanos;
		private long firstByteNanos;
		private volatile long lastProgressNanos;
		private long maxReadWaitNanos;
		private int readCalls;
		private int bytesRead;
		private int decodedBytes = -1;

		BodyReadTiming(InputStream delegate, long headersNanos) {
			this.delegate = delegate;
			this.headersNanos = headersNanos;
			this.lastProgressNanos = headersNanos;
		}

		@Override
		public int read() throws IOException {
			long started = System.nanoTime();
			try {
				int value = this.delegate.read();
				recordRead(started, value < 0 ? 0 : 1);
				return value;
			} catch (IOException exception) {
				recordRead(started, 0);
				throw exception;
			}
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			long started = System.nanoTime();
			try {
				int count = this.delegate.read(bytes, offset, length);
				recordRead(started, Math.max(0, count));
				return count;
			} catch (IOException exception) {
				recordRead(started, 0);
				throw exception;
			}
		}

		private void recordRead(long started, int count) {
			long finished = System.nanoTime();
			this.readCalls++;
			this.maxReadWaitNanos = Math.max(this.maxReadWaitNanos, finished - started);
			if (count > 0) {
				this.lastProgressNanos = finished;
				if (this.firstByteNanos == 0L) {
					this.firstByteNanos = finished;
				}
				this.bytesRead += count;
			}
		}

		@Override
		public void close() throws IOException {
			this.delegate.close();
		}

		int bytesRead() {
			return this.bytesRead;
		}

		int readCalls() {
			return this.readCalls;
		}

		long firstByteMillis() {
			return this.firstByteNanos == 0L ? -1L : millis(this.firstByteNanos - this.headersNanos);
		}

		long maxReadWaitMillis() {
			return millis(this.maxReadWaitNanos);
		}
	}

	static final class TimedInputStream extends InputStream {
		private final InputStream delegate;
		private long readNanos;
		private int remaining;

		TimedInputStream(InputStream delegate, int limit) {
			this.delegate = delegate;
			this.remaining = limit;
		}

		@Override
		public int read() throws IOException {
			long started = System.nanoTime();
			try {
				int value = this.delegate.read();
				if (value >= 0) account(1);
				return value;
			} finally {
				this.readNanos += System.nanoTime() - started;
			}
		}

		@Override
		public int read(byte[] bytes, int offset, int length) throws IOException {
			long started = System.nanoTime();
			try {
				int read = this.delegate.read(bytes, offset, Math.min(length, remaining + 1));
				if (read > 0) account(read);
				return read;
			} finally {
				this.readNanos += System.nanoTime() - started;
			}
		}

		private void account(int read) throws ResponseTooLarge {
			if (read > remaining) throw new ResponseTooLarge();
			remaining -= read;
		}

		@Override
		public void close() throws IOException {
			this.delegate.close();
		}

		private long readNanos() {
			return this.readNanos;
		}
	}

	/**
	 * Enforces ~{@code SPACING_MS} between request starts without holding a lock during sleep.
	 * Callers sleep only for their own booked slot; other workers can claim later slots meanwhile.
	 */
	private static void waitForSlot() {
		long sleepMs;
		while (true) {
			long now = System.currentTimeMillis();
			long current = NEXT_REQUEST_AT_MILLIS.get();
			long scheduled = Math.max(now, current);
			if (NEXT_REQUEST_AT_MILLIS.compareAndSet(current, scheduled + SPACING_MS)) {
				sleepMs = scheduled - now;
				break;
			}
		}
		if (sleepMs <= 0L) {
			return;
		}
		try {
			Thread.sleep(sleepMs);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	public static String undashed(UUID uuid) {
		return uuid == null ? "" : uuid.toString().replace("-", "").toLowerCase(Locale.ROOT);
	}

	public static UUID parseUndashedUuid(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String hex = raw.trim().replace("-", "").toLowerCase(Locale.ROOT);
		if (hex.length() != 32) {
			return null;
		}
		try {
			String dashed = hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16)
				+ "-" + hex.substring(16, 20) + "-" + hex.substring(20);
			return UUID.fromString(dashed);
		} catch (IllegalArgumentException exception) {
			return null;
		}
	}

	
	public static CompletableFuture<Optional<JsonObject>> status(UUID uuid) {
		String id = undashed(uuid);
		return CompletableFuture.supplyAsync(() -> {
			waitForSlot();
			return getJson(WORKER_BASE + "/hypixel/status/" + id);
		}, EXECUTOR);
	}


	/** Public username history, ordered from oldest to newest. */
	public static CompletableFuture<Optional<JsonArray>> usernameHistory(UUID uuid) {
		return UsernameHistoryClient.load(uuid, HTTP, EXECUTOR);
	}

	public record UuidName(UUID uuid, String name) {
	}
}
