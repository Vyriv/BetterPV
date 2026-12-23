package dev.vy.betterpv.client.api;

import com.mojang.authlib.exceptions.AuthenticationException;
import com.mojang.authlib.exceptions.InvalidCredentialsException;
import com.mojang.authlib.minecraft.MinecraftSessionService;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.SessionAuthPolicy.RenewOutcome;
import dev.vy.betterpv.client.api.SessionAuthProtocol.Attempt;
import dev.vy.betterpv.client.api.SessionAuthProtocol.Credentials;
import dev.vy.betterpv.client.api.SessionAuthProtocol.Signer;
import dev.vy.betterpv.client.api.SessionAuthProtocol.Transport;
import dev.vy.betterpv.client.api.SessionAuthReport.Event;
import dev.vy.betterpv.client.api.SessionAuthReport.Retry;
import dev.vy.betterpv.client.api.SessionAuthReport.Stage;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

/**
 * BetterPV session proof and renewal for api.vyriv.dev.
 *
 * <p>Minecraft access tokens are used only for the official Mojang/authlib
 * {@link MinecraftSessionService#joinServer} call. They are never sent to
 * api.vyriv.dev / Vyriv / Cloudflare / logging.
 */
public final class BetterPvSessionAuth {
	private static final long MOJANG_COOLDOWN_MILLIS = 60_000L;
	private static final long CONNECTION_WAIT_NANOS = TimeUnit.SECONDS.toNanos(8);
	private static final SessionAuthConnectionGate CONNECTION_GATE = new SessionAuthConnectionGate(System::nanoTime);
	private static final Object LOCK = new Object();
	private static final ExecutorService AUTH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "BetterPV-SessionAuth");
		t.setDaemon(true);
		return t;
	});

	static volatile SessionAuthProtocol protocol = new SessionAuthProtocol(BetterPvApiEndpoint.base(), BuildVersion.VALUE);
	static volatile Transport authTransport = request -> SessionAuthProtocol.sendHttp(HypixelApiClient.http(), request);
	static volatile Signer requestSigner = transcript -> BetterPvInstallKey.load().sign(transcript);
	static volatile Supplier<UUID> profileIdentity = BetterPvSessionAuth::currentProfileId;

	// Instance identity is the authentication generation, even when the UUID is reused.
	private record AuthOwner(UUID profileId) {}
	private static AuthOwner activeOwner;
	public static final class RequestScope {
		private volatile long resourceRetryAtNanos;

		private RequestScope() {}
	}
	private static RequestScope requestScope;

	private static Credentials credentials;
	private static boolean accessRejected;
	private static boolean recoveredDuringGrant;
	private static SessionRenewal renewal;
	private static Event diagnostic;
	private static URI failedResource;
	private static long resourceFailureAtNanos;
	private static final SessionAuthPolicy.CredentialBackoff CREDENTIAL_BACKOFF = new SessionAuthPolicy.CredentialBackoff();
	private static long nextMojangAuthAttemptNanos;
	private static Failure cooldownFailure = Failure.NONE;
	private static CompletableFuture<Optional<String>> inFlight;
	private static volatile Failure lastFailure = Failure.NONE;
	private static volatile long lastChatNoticeAtMillis;
	private static volatile String lastChatNotice;
	private static long lastClockNoticeNanos;
	private static final URI CLOCK_HELP_URI = URI.create("https://support.microsoft.com/en-us/windows/experience/personalization/set-time-date-and-time-zone-settings-in-windows");

	public enum Failure {
		NONE(""),
		MISSING_SESSION("BetterPV could not authenticate /pv (missing Minecraft session)"),
		OFFLINE_SESSION("BetterPV could not authenticate /pv (offline / Fabric session)"),
		JOIN_SERVER_FAILED("BetterPV could not authenticate /pv (Minecraft session service failed). Wait a minute before retrying."),
		INVALID_CREDENTIALS("BetterPV could not verify your Minecraft login because it expired during this session. Restart Minecraft from your launcher (sign in again if asked), then use /pv."),
		MOJANG_RATE_LIMITED("BetterPV authentication is rate-limited by Minecraft. Wait a minute before retrying /pv."),
		SERVER_CONNECTING("BetterPV authentication will start once your server connection is ready."),
		SERVER_AUTH_UNAVAILABLE("BetterPV authentication service is unavailable. Try again shortly."),
		AUTH_PROTOCOL_UNAVAILABLE("BetterPV V3 authentication is unavailable on this API."),
		AUTH_RATE_LIMITED("BetterPV authentication is rate-limited. Try again shortly."),
		RESOURCE_RATE_LIMITED("BetterPV profile requests are rate-limited. Try again shortly."),
		AUTH_RENEWAL_CONFLICT("BetterPV could not recover this session."),
		ACCESS_RESTRICTED("BetterPV API access is restricted."),
		AUTH_COOLDOWN("BetterPV authentication is paused. Wait a minute before retrying /pv."),
		AUTH_REJECTED("BetterPV could not authenticate /pv (session proof rejected)"),
		CLOCK_OUT_OF_SYNC("Your system clock is out of sync"),
		AUTH_HTTP("BetterPV could not authenticate /pv (auth HTTP error)"),
		ACCESS_UNAVAILABLE("BetterPV could not obtain API access. Try again shortly.");

		private final String userMessage;

		Failure(String userMessage) {
			this.userMessage = userMessage;
		}

		public String userMessage() {
			return userMessage;
		}
	}

	private BetterPvSessionAuth() {
	}

	public static void invalidate() {
		synchronized (LOCK) {
			observeOwnerLocked();
			invalidateGenerationLocked();
		}
	}

	private static void invalidateGenerationLocked() {
		CONNECTION_GATE.signalWaiters();
		clearTokenLocked();
		inFlight = null;
		diagnostic = null;
		failedResource = null;
		lastFailure = Failure.NONE;
		if (activeOwner != null) {
			activeOwner = new AuthOwner(activeOwner.profileId());
			requestScope = new RequestScope();
		}
	}

	private static void clearTokenLocked() {
		credentials = null;
		accessRejected = false;
		recoveredDuringGrant = false;
		renewal = null;
	}

	static boolean handleResourceFailure(RequestScope scope, HttpResponse<?> response, String responseBody, long elapsedMillis, int attempt) {
		String cause = SessionAuthPolicy.responseCause(response.statusCode(), responseBody);
		Failure failure = resourceAuthFailure(response, cause);
		boolean invalidatesAccess = failure == Failure.AUTH_REJECTED && response.statusCode() == 401 && invalidatesSession(cause);
		synchronized (LOCK) {
			if (!isCurrent(scope) || !usedCurrentAccess(response.request())) return false;
			if (invalidatesAccess) accessRejected = true;
			if (ProtectedGet.localRateLimit(response)) {
				long delay = Math.min(60_000L, ProtectedGet.retryAfterMillis(response));
				if (delay > 0L) {
					long now = protocol.nowNanos();
					if (delay > cooldownMillis(scope.resourceRetryAtNanos, now)) {
						scope.resourceRetryAtNanos = now + TimeUnit.MILLISECONDS.toNanos(delay);
					}
				}
			}
			if (failure == Failure.NONE) return false;
			if (failure == Failure.CLOCK_OUT_OF_SYNC && response.statusCode() == 401 && attempt == 1
				&& protocol.correctResourceClock(response, elapsedMillis)) return true;
			failedResource = response.request().uri();
			resourceFailureAtNanos = System.nanoTime();
			lastFailure = failure;
			diagnostic = new Event(Stage.RESOURCE, cause, response.statusCode(), elapsedMillis, attempt,
				invalidatesAccess ? Retry.RETAINED_FOR_LATER : Retry.NOT_APPLICABLE,
				SessionAuthProtocol.safeId(response.request().headers().firstValue("X-BetterPV-Correlation-ID").orElse("")),
				ProtectedGet.serverRequestId(response));
			return invalidatesAccess;
		}
	}

	/** Auth middleware errors have explicit causes. Proxy failures can have the same HTTP status. */
	static Failure resourceAuthFailure(HttpResponse<?> response, String cause) {
		int status = response.statusCode();
		if (status == 429) return Failure.RESOURCE_RATE_LIMITED;
		if (response.headers().firstValue("X-Hypixel-Upstream-Status").isPresent()
			|| response.headers().firstValue("X-Hypixel-Cache").isPresent()) return Failure.NONE;
		if (status == 426) return Failure.AUTH_PROTOCOL_UNAVAILABLE;
		if (status >= 500) return switch (cause) {
			case "session_auth_unavailable" -> Failure.SERVER_AUTH_UNAVAILABLE;
			case "access_check_unavailable" -> Failure.ACCESS_UNAVAILABLE;
			default -> Failure.NONE;
		};
		if (status == 401 || status == 403) return switch (cause) {
			case "request_timestamp_out_of_window" -> Failure.CLOCK_OUT_OF_SYNC;
			case "access_restricted", "session_access_denied" -> Failure.ACCESS_RESTRICTED;
			case "auth_upgrade_required" -> Failure.AUTH_PROTOCOL_UNAVAILABLE;
			case "unauthorized", "session_revoked_or_expired", "invalid_request_proof", "request_replayed" -> Failure.AUTH_REJECTED;
			default -> Failure.NONE;
		};
		return Failure.NONE;
	}

	static void handleResourceSuccess(RequestScope scope, HttpRequest request, long startedNanos) {
		if (lastFailure == Failure.NONE) return;
		synchronized (LOCK) {
			if (!isCurrent(scope) || lastFailure == Failure.NONE || diagnostic == null || diagnostic.stage() != Stage.RESOURCE
				|| startedNanos - resourceFailureAtNanos < 0L || !request.uri().equals(failedResource) || !usedCurrentAccess(request)) return;
			BetterPV.LOGGER.debug("BetterPV resource auth failure resolved; status={} cause={} correlationId={} serverRequestId={}",
				diagnostic.status(), diagnostic.reason(), diagnostic.correlationId(), diagnostic.serverRequestId());
			diagnostic = null;
			failedResource = null;
			lastFailure = Failure.NONE;
		}
	}

	private static boolean usedCurrentAccess(HttpRequest request) {
		return credentials != null && request.headers().firstValue("Authorization")
			.filter((SessionAuthProtocol.ACCESS + " " + credentials.access())::equals).isPresent();
	}

	static String unauthorizedCause(String responseBody) {
		return SessionAuthPolicy.responseCause(responseBody);
	}

	static boolean invalidatesSession(String cause) {
		return "unauthorized".equals(cause) || "session_revoked_or_expired".equals(cause);
	}

	private static Component clockFailChat(String report) {
		return Component.literal("[BetterPV] Profile lookup failed: your system clock is out of sync. ")
				.append(Component.literal("[How to fix]").setStyle(Style.EMPTY
					.withColor(0x55FFFF).withUnderlined(true)
					.withClickEvent(new ClickEvent.OpenUrl(CLOCK_HELP_URI))))
			.append(" ").append(reportLink(report));
	}

	private static long remainingAuthCooldownMillis() {
		return cooldownMillis(nextMojangAuthAttemptNanos, protocol.nowNanos());
	}

	static long resourceAuthCooldownMillis(RequestScope scope) {
		synchronized (LOCK) {
			if (!isCurrent(scope) || isTokenValid()) return 0L;
			if (!canRenew()) return remainingAuthCooldownMillis();
			return renewal == null ? 0L : cooldownMillis(renewal.retryAt, protocol.nowNanos());
		}
	}

	static long resourceRateLimitMillis(RequestScope scope) {
		if (scope == null) return 0L;
		long until = scope.resourceRetryAtNanos;
		return until == 0L || !isCurrent(scope) ? 0L : cooldownMillis(until, protocol.nowNanos());
	}

	private static long cooldownMillis(long deadline, long now) {
		long remaining = deadline - now;
		return deadline != 0L && remaining > 0L ? TimeUnit.NANOSECONDS.toMillis(remaining - 1L) + 1L : 0L;
	}

	private static boolean cooldownActive() {
		synchronized (LOCK) {
			long remaining = remainingAuthCooldownMillis();
			if (remaining > 0L && cooldownFailure == Failure.INVALID_CREDENTIALS
				&& !CREDENTIAL_BACKOFF.appliesTo(currentCredentialKey())) {
				BetterPV.LOGGER.info("BetterPV Minecraft login changed; session proof may resume");
				nextMojangAuthAttemptNanos = 0L;
				remaining = 0L;
			}
			if (remaining > 0L) {
				// Keep a more useful exchange failure visible while still blocking another
				// Mojang proof. A successful joinServer followed by a backend 502 used to
				// be replaced with AUTH_COOLDOWN on the next caller.
				if (lastFailure == Failure.NONE || lastFailure == Failure.AUTH_COOLDOWN
					|| lastFailure == cooldownFailure) {
					lastFailure = cooldownFailure;
				}
				BetterPV.LOGGER.debug("BetterPV session auth skipped; cooldown active for {}ms", remaining);
				return true;
			}
			if (nextMojangAuthAttemptNanos != 0L) {
				BetterPV.LOGGER.info("BetterPV session auth cooldown expired; authentication may resume");
				nextMojangAuthAttemptNanos = 0L;
			}
			return false;
		}
	}

	private static void pauseAuth(Failure failure, long pauseMillis) {
		nextMojangAuthAttemptNanos = protocol.nowNanos() + TimeUnit.MILLISECONDS.toNanos(pauseMillis);
		cooldownFailure = failure;
		lastFailure = failure;
	}

	private static void setFailure(AuthOwner owner, Failure failure, Stage stage) {
		synchronized (LOCK) {
			if (!ownsLocked(owner)) return;
			lastFailure = failure;
			diagnostic = Event.local(stage, failure);
		}
	}

	public static Failure lastFailure() {
		return lastFailure == null ? Failure.NONE : lastFailure;
	}

	/** User-facing reason when JWT auth is unavailable; empty when OK. */
	/** Applies the V3 access token and proof of possession. */
	public static boolean applyAuthHeaders(HttpRequest.Builder builder, URI uri) {
		return applyAuthHeaders(builder, uri, requestScope(), null, UUID.randomUUID().toString());
	}

	public static RequestScope requestScope() {
		synchronized (LOCK) {
			observeOwnerLocked();
			return requestScope;
		}
	}

	public static boolean isCurrent(RequestScope scope) {
		return scope != null && scope == requestScope();
	}

	static boolean hasReplacement(RequestScope scope, HttpRequest rejected) {
		synchronized (LOCK) {
			return isCurrent(scope) && isTokenValid()
				&& !usedCurrentAccess(rejected);
		}
	}

	static boolean applyAuthHeaders(HttpRequest.Builder builder, URI uri, RequestScope scope, ProtectedGet.Budget budget, String correlation) {
		AuthOwner owner;
		CompletableFuture<Optional<String>> future;
		synchronized (LOCK) {
			owner = observeOwnerLocked();
			if (scope != requestScope) return false;
			if (owner == null) {
				recordMissingSessionLocked(correlation);
				return false;
			}
			future = isTokenValid() ? null : requestTokenLocked(owner);
		}
		if (future != null) {
			try {
				var bearer = budget == null ? future.join() : future.get(budget.remainingNanos(true), TimeUnit.NANOSECONDS);
				if (bearer.isEmpty()) {
					synchronized (LOCK) {
						if (ownsLocked(owner) && lastFailure == Failure.NONE) setFailure(owner, Failure.ACCESS_UNAVAILABLE, Stage.LOCAL);
					}
					return false;
				}
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				return false;
			} catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
				// Other callers can still be waiting for this shared authentication attempt.
				return false;
			}
		}
		try {
			return signAccess(owner, builder, uri, correlation);
		} catch (Exception exception) {
			setFailure(owner, Failure.AUTH_HTTP, Stage.LOCAL);
			return false;
		}
	}

	static boolean applyCachedAuthHeaders(HttpRequest.Builder builder, URI uri, RequestScope scope, String correlation) {
		AuthOwner owner;
		synchronized (LOCK) {
			owner = observeOwnerLocked();
			if (scope == null || scope != requestScope || !isTokenValid()) return false;
		}
		try {
			return signAccess(owner, builder, uri, correlation);
		} catch (Exception exception) {
			return false;
		}
	}

	private static boolean signAccess(AuthOwner owner, HttpRequest.Builder builder, URI uri, String correlation) throws Exception {
		Credentials current;
		synchronized (LOCK) {
			if (!ownsLocked(owner) || !isTokenValid()) return false;
			current = credentials;
		}
		var proof = protocol.access(uri, current.access(), correlation, requestSigner);
		synchronized (LOCK) {
			// The previous access JWT remains usable during a normal rotation.
			if (!ownsLocked(owner) || credentials == null || !current.hasAccess(protocol.nowNanos()) || (credentials == current && accessRejected)) return false;
			proof.apply(builder);
			return true;
		}
	}

	private static final class BuildVersion {
		private static final String VALUE = sanitizedBuild();

		private static String sanitizedBuild() {
			String version = modVersion().replaceAll("[^a-zA-Z0-9.+-]", "");
			return version.substring(0, Math.min(32, version.length()));
		}
	}

	/** Reports a current failure for this resource or a shared authentication failure in the same scope. */
	static Optional<String> reportFailure(RequestScope scope, URI resource, long startedNanos, boolean authorizationUnavailable) {
		Minecraft mc = Minecraft.getInstance();
		Failure failure;
		Event reported;
		String report;
		synchronized (LOCK) {
			observeOwnerLocked();
			failure = lastFailure;
			reported = diagnostic;
			if (scope != requestScope || failure == Failure.NONE) return Optional.empty();
			if (reported != null && reported.stage() == Stage.RESOURCE) {
				if (!resource.equals(failedResource) || resourceFailureAtNanos - startedNanos < 0L) return Optional.empty();
			} else if (!authorizationUnavailable && isTokenValid()) {
				return Optional.empty();
			}
			if (failure == Failure.RESOURCE_RATE_LIMITED || mc == null || mc.gui == null || !shouldNotifyLocked(failure)) return Optional.of(failure.userMessage());
			report = copyableReport(failure);
		}
		mc.execute(() -> {
			synchronized (LOCK) {
				observeOwnerLocked();
				if (scope == requestScope && failure == lastFailure && reported == diagnostic && mc.gui != null) {
					mc.gui.hud.getChat().addClientSystemMessage(failure == Failure.CLOCK_OUT_OF_SYNC
						? clockFailChat(report) : authFailChat(report, failure));
				}
			}
		});
		return Optional.of(failure.userMessage());
	}

	private static boolean shouldNotifyLocked(Failure failure) {
		if (failure == Failure.CLOCK_OUT_OF_SYNC) {
			long now = System.nanoTime();
			if (lastClockNoticeNanos != 0L && now - lastClockNoticeNanos < TimeUnit.SECONDS.toNanos(15)) return false;
			lastClockNoticeNanos = now;
			return true;
		}
		long now = System.currentTimeMillis();
		if (failure.name().equals(lastChatNotice) && now - lastChatNoticeAtMillis < 15_000L) return false;
		lastChatNotice = failure.name();
		lastChatNoticeAtMillis = now;
		return true;
	}

	private static Component authFailChat(String report, Failure failure) {
		return Component.literal(failure.userMessage() + " ")
			.setStyle(Style.EMPTY.withColor(0xFFAAAAAA))
			.append(reportLink(report));
	}

	private static Component reportLink(String report) {
		return Component.literal("Click to copy a report to DM Vyriv")
			.setStyle(Style.EMPTY
				.withColor(0xFFD36A)
				.withUnderlined(true)
				.withClickEvent(new ClickEvent.CopyToClipboard(report))
				.withHoverEvent(new HoverEvent.ShowText(
					Component.literal("Click to copy, then paste it to Vyriv on Discord")
				)));
	}

	private static String copyableReport(Failure failure) {
		synchronized (LOCK) {
			String minecraft = FabricLoader.getInstance().getModContainer("minecraft")
				.map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse("unavailable");
			return SessionAuthReport.format(modVersion(), minecraft, failure, diagnostic, credentials,
				accessRejected, renewal, recoveredDuringGrant, protocol.nowNanos(), ManagementFactory.getRuntimeMXBean().getUptime());
		}
	}

	private static String modVersion() {
		return FabricLoader.getInstance().getModContainer(BetterPV.MOD_ID)
			.map(container -> container.getMetadata().getVersion().getFriendlyString())
			.orElse("unknown");
	}

	/** Starts authentication for a resource consumer and shares pending work with concurrent callers. */
	public static CompletableFuture<Optional<String>> bearerTokenAsync() {
		synchronized (LOCK) {
			return requestTokenLocked(observeOwnerLocked());
		}
	}

	static CompletableFuture<Optional<String>> bearerTokenAsync(RequestScope scope) {
		synchronized (LOCK) {
			AuthOwner owner = observeOwnerLocked();
			return scope == requestScope ? requestTokenLocked(owner) : CompletableFuture.completedFuture(Optional.empty());
		}
	}

	private static CompletableFuture<Optional<String>> requestTokenLocked(AuthOwner owner) {
		if (owner == null) {
			if (lastFailure != Failure.MISSING_SESSION) recordMissingSessionLocked("");
			return CompletableFuture.completedFuture(Optional.empty());
		}
		if (isTokenValid()) {
			return CompletableFuture.completedFuture(Optional.of(credentials.access()));
		}
		if (inFlight != null && !inFlight.isDone()) return inFlight;
		boolean renew = canRenew();
		if (!renew && credentials != null) clearTokenLocked();
		if (renew ? renewal != null && !renewal.maySend(protocol.nowNanos()) : cooldownActive()) {
			return CompletableFuture.completedFuture(Optional.empty());
		}
		inFlight = CompletableFuture.supplyAsync(() -> {
			try {
				Optional<String> result = renew ? renewOnce(owner) : authenticateOnce(owner);
				synchronized (LOCK) {
					return ownsLocked(owner) ? result : Optional.empty();
				}
			} catch (RuntimeException error) {
				setFailure(owner, Failure.AUTH_HTTP, Stage.LOCAL);
				return Optional.empty();
			}
		}, AUTH_EXECUTOR);
		return inFlight;
	}

	private static void recordMissingSessionLocked(String correlation) {
		lastFailure = Failure.MISSING_SESSION;
		diagnostic = new Event(Stage.LOCAL, lastFailure.name(), -1, -1L, 0, Retry.NOT_APPLICABLE,
			SessionAuthProtocol.safeId(correlation), "unavailable");
	}

	private static boolean isTokenValid() {
		return credentials != null && !accessRejected && credentials.hasAccess(protocol.nowNanos());
	}

	private static boolean canRenew() {
		return credentials != null && credentials.canRenew(protocol.nowNanos());
	}

	private static Optional<String> usableAccessLocked() {
		return isTokenValid() ? Optional.of(credentials.access()) : Optional.empty();
	}

	// Account switchers can replace the Minecraft user mid-game; never send one account's JWT for another.
	private static AuthOwner observeOwnerLocked() {
		UUID current = profileIdentity.get();
		if (Objects.equals(current, activeOwner == null ? null : activeOwner.profileId())) return activeOwner;
		CONNECTION_GATE.signalWaiters();
		clearTokenLocked();
		inFlight = null;
		nextMojangAuthAttemptNanos = 0L;
		cooldownFailure = Failure.NONE;
		CREDENTIAL_BACKOFF.reset();
		lastFailure = Failure.NONE;
		diagnostic = null;
		failedResource = null;
		lastChatNotice = null;
		activeOwner = current == null ? null : new AuthOwner(current);
		requestScope = current == null ? null : new RequestScope();
		return activeOwner;
	}

	private static boolean ownsLocked(AuthOwner owner) {
		return observeOwnerLocked() == owner && owner != null;
	}

	private static boolean owns(AuthOwner owner) {
		synchronized (LOCK) {
			return ownsLocked(owner);
		}
	}

	private static UUID currentProfileId() {
		Minecraft mc = Minecraft.getInstance();
		User user = mc == null ? null : mc.getUser();
		return user == null ? null : user.getProfileId();
	}

	private static String currentCredentialKey() {
		Minecraft mc = Minecraft.getInstance();
		User user = mc == null ? null : mc.getUser();
		return user == null ? null : SessionAuthPolicy.credentialKey(user.getProfileId(), user.getAccessToken());
	}

	private static void installCredentialsLocked(Credentials next) {
		credentials = next;
		accessRejected = false;
		renewal = null;
		lastFailure = Failure.NONE;
	}

	private static Optional<String> renewOnce(AuthOwner owner) {
		// Recovering an expired access JWT can require one fresh rotation of its successor.
		boolean clockRetried = false;
		for (int hop = 0; hop < 2; hop++) {
			Credentials source;
			SessionRenewal operation;
			synchronized (LOCK) {
				if (!ownsLocked(owner)) return Optional.empty();
				if (!canRenew()) return usableAccessLocked();
				source = credentials;
				if (renewal == null) renewal = new SessionRenewal();
				operation = renewal;
				operation.attempts++;
			}
			String correlation = UUID.randomUUID().toString();
			HttpRequest request;
			try {
				request = protocol.renewal(owner.profileId(), source.renewal(), operation.operationId, correlation, requestSigner);
			} catch (Exception exception) {
				synchronized (LOCK) {
					if (!ownsLocked(owner)) return Optional.empty();
					operation.defer(RenewOutcome.PROOF_REJECTED, 0L, protocol.nowNanos(), source.grantDeadline());
					lastFailure = Failure.AUTH_HTTP;
					diagnostic = Event.local(Stage.RENEWAL, lastFailure);
					return usableAccessLocked();
				}
			}
			synchronized (LOCK) {
				if (!ownsLocked(owner) || !source.canRenew(protocol.nowNanos())) return Optional.empty();
			}
			Attempt attempt = protocol.send(request, authTransport);
			RenewOutcome outcome = SessionAuthPolicy.classifyRenewal(attempt);
			Credentials next = null;
			if (outcome == RenewOutcome.RENEWED) {
				try {
					next = SessionAuthProtocol.parseCredentials(attempt, owner.profileId(), source.publicKey(), source);
				} catch (RuntimeException invalid) {
					outcome = RenewOutcome.INCOMPLETE;
				}
			}
			synchronized (LOCK) {
				if (!ownsLocked(owner) || credentials != source || renewal != operation) return Optional.empty();
				if (outcome == RenewOutcome.CLOCK && !clockRetried && protocol.correctClock(attempt)) {
					clockRetried = true;
					hop--;
					BetterPV.LOGGER.info("BetterPV auth clock corrected from HTTPS API response; retrying renewal");
					continue;
				}
				if (next == null) return failedRenewalLocked(source, operation, attempt, outcome, correlation);
				installCredentialsLocked(next);
				recoveredDuringGrant |= next.recovered();
				Retry result = next.recovered() ? Retry.RECOVERED : Retry.ROTATED;
				diagnostic = Event.attempt(Stage.RENEWAL, "success", attempt, operation.attempts, result, correlation);
				if (!isTokenValid() && next.recovered() && canRenew() && hop == 0) continue;
			}
			synchronized (LOCK) {
				return ownsLocked(owner) ? usableAccessLocked() : Optional.empty();
			}
		}
		return Optional.empty();
	}

	private static Optional<String> failedRenewalLocked(Credentials source, SessionRenewal operation, Attempt attempt,
		RenewOutcome outcome, String correlation) {
		long now = protocol.nowNanos();
		Retry retry = Retry.STOPPED;
		Failure failure = switch (outcome) {
			case CLOCK -> Failure.CLOCK_OUT_OF_SYNC;
			case RATE_LIMITED -> Failure.AUTH_RATE_LIMITED;
			case CONTENTION, SERVER_UNAVAILABLE -> Failure.SERVER_AUTH_UNAVAILABLE;
			case UNSUPPORTED -> Failure.AUTH_PROTOCOL_UNAVAILABLE;
			case CONFLICT -> Failure.AUTH_RENEWAL_CONFLICT;
			case BLOCKED -> Failure.ACCESS_RESTRICTED;
			case GRANT_ENDED, PROOF_REJECTED -> Failure.AUTH_REJECTED;
			default -> Failure.AUTH_HTTP;
		};
		long retryAfter = attempt.retryAfterMillis();
		if (outcome == RenewOutcome.GRANT_ENDED || outcome == RenewOutcome.BLOCKED) {
			clearTokenLocked();
			pauseAuth(failure, Math.max(remainingAuthCooldownMillis(), outcome == RenewOutcome.BLOCKED ? 60_000L : 5_000L));
		} else {
			operation.defer(outcome, retryAfter, now, source.grantDeadline());
			if (outcome != RenewOutcome.CONFLICT) retry = Retry.RETAINED_FOR_LATER;
		}
		lastFailure = failure;
		String reason = switch (outcome) {
			case CONTENTION -> "server_contention";
			case UNSUPPORTED -> "unsupported_protocol";
			default -> attempt.reply() == null ? attempt.delivery().name()
				: outcome == RenewOutcome.INCOMPLETE ? "invalid_or_incomplete_response"
				: attempt.reply().cause().equals("unknown") ? outcome.name() : attempt.reply().cause();
		};
		diagnostic = Event.attempt(Stage.RENEWAL, reason, attempt, operation.attempts, retry, correlation);
		BetterPV.LOGGER.info("BetterPV auth stage=renewal reason={} httpStatus={} elapsedMs={} attempt={} retry={} correlationId={} serverRequestId={}",
			diagnostic.reason(), diagnostic.status(), diagnostic.elapsedMillis(), diagnostic.attempt(), retry,
			diagnostic.correlationId(), diagnostic.serverRequestId());
		return usableAccessLocked();
	}

	private static Optional<String> authenticateOnce(AuthOwner owner) {
		synchronized (LOCK) {
			if (!ownsLocked(owner) || cooldownActive()) return Optional.empty();
		}
		Minecraft mc = Minecraft.getInstance();
		User user = mc == null ? null : mc.getUser();
		if (user == null || user.getName() == null || user.getName().isBlank()) {
			setFailure(owner, Failure.MISSING_SESSION, Stage.LOCAL);
			return Optional.empty();
		}
		if (!owner.profileId().equals(user.getProfileId())) return Optional.empty();
		String accessToken = user.getAccessToken();
		if (looksLikeOfflineDevSession(accessToken)) {
			setFailure(owner, Failure.OFFLINE_SESSION, Stage.LOCAL);
			return Optional.empty();
		}
		long generation = awaitConnection(mc, owner);
		if (generation < 0L) return Optional.empty();
		String correlation = UUID.randomUUID().toString();
		try {
			BetterPvInstallKey key = BetterPvInstallKey.load();
			return exchangeProof(owner, user.getName(), key.publicKey(), key::sign,
				serverId -> joinForProof(owner, mc, accessToken, serverId, generation, correlation), authTransport, correlation);
		} catch (Exception exception) {
			if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
			setFailure(owner, Failure.AUTH_HTTP, Stage.LOCAL);
			return Optional.empty();
		}
	}

	private static Optional<String> exchangeProof(AuthOwner owner, String username, String publicKey, Signer signer,
		Predicate<String> join, Transport transport, String correlation) throws Exception {
		if (!owns(owner)) return Optional.empty();
		String clientNonce = SessionAuthProtocol.newClientNonce();
		Attempt challengeReply = protocol.send(protocol.challenge(username, publicKey, clientNonce, correlation), transport);
		if (!owns(owner)) return Optional.empty();
		SessionAuthProtocol.Challenge challenge;
		try {
			if (challengeReply.reply() == null || !challengeReply.reply().successful()) {
				return failedExchange(owner, Stage.CHALLENGE, challengeReply, 1, correlation, false);
			}
			challenge = SessionAuthProtocol.parseChallenge(challengeReply.reply(), username, publicKey, clientNonce);
		} catch (RuntimeException invalid) {
			return failedExchange(owner, Stage.CHALLENGE, challengeReply, 1, correlation, true);
		}
		if (!join.test(challenge.serverId()) || !owns(owner)) return Optional.empty();
		HttpRequest request = protocol.exchange(challenge, username, publicKey, signer, correlation);
		if (!owns(owner)) return Optional.empty();
		Attempt exchange = protocol.send(request, transport);
		int attempt = 1;
		if (exchange.reply() != null && (exchange.reply().status() == 502 || exchange.reply().status() == 504)
			&& "mojang_unavailable".equals(exchange.reply().cause()) && exchange.reply().retryAfterMillis() == 0L && owns(owner)) {
			exchange = protocol.send(request, transport);
			attempt++;
		}
		if (!owns(owner)) return Optional.empty();
		if (exchange.reply() == null || !exchange.reply().successful()) {
			return failedExchange(owner, Stage.EXCHANGE, exchange, attempt, correlation, false);
		}
		Credentials issued;
		try {
			issued = SessionAuthProtocol.parseCredentials(exchange, owner.profileId(), publicKey, null);
		} catch (RuntimeException invalid) {
			return failedExchange(owner, Stage.EXCHANGE, exchange, attempt, correlation, true);
		}
		synchronized (LOCK) {
			if (!ownsLocked(owner)) return Optional.empty();
			installCredentialsLocked(issued);
			recoveredDuringGrant = false;
			diagnostic = Event.attempt(Stage.EXCHANGE, "success", exchange, attempt, Retry.NOT_APPLICABLE, correlation);
		}
		synchronized (LOCK) {
			return ownsLocked(owner) ? usableAccessLocked() : Optional.empty();
		}
	}

	private static Optional<String> failedExchange(AuthOwner owner, Stage stage, Attempt attempt, int number,
		String correlation, boolean malformed) {
		var outcome = malformed ? RenewOutcome.INCOMPLETE : SessionAuthPolicy.classifyRenewal(attempt);
		Failure failure = switch (outcome) {
			case UNSUPPORTED -> Failure.AUTH_PROTOCOL_UNAVAILABLE;
			case RATE_LIMITED -> Failure.AUTH_RATE_LIMITED;
			case CONTENTION, SERVER_UNAVAILABLE -> Failure.SERVER_AUTH_UNAVAILABLE;
			case BLOCKED -> Failure.ACCESS_RESTRICTED;
			case GRANT_ENDED, PROOF_REJECTED -> Failure.AUTH_REJECTED;
			default -> Failure.AUTH_HTTP;
		};
		String reason = malformed ? "invalid_or_incomplete_response" : attempt.reply() == null ? attempt.delivery().name()
			: attempt.reply().cause().equals("unknown") ? outcome.name() : attempt.reply().cause();
		synchronized (LOCK) {
			if (!ownsLocked(owner)) return Optional.empty();
			long retryAfter = attempt.retryAfterMillis();
			pauseAuth(failure, Math.max(Math.max(5_000L, retryAfter), remainingAuthCooldownMillis()));
			diagnostic = Event.attempt(stage, reason, attempt, number, Retry.STOPPED, correlation);
		}
		return Optional.empty();
	}

	private static boolean joinForProof(AuthOwner owner, Minecraft mc, String accessToken, String serverId,
		long connectionGeneration, String correlation) {
		if (readConnectionGeneration(mc, TimeUnit.SECONDS.toNanos(2)) != connectionGeneration) {
			setFailure(owner, Failure.SERVER_CONNECTING, Stage.MOJANG_PROOF);
			return false;
		}
		synchronized (LOCK) {
			if (!ownsLocked(owner) || cooldownActive()) return false;
			if (!CONNECTION_GATE.beginProof(connectionGeneration)) {
				setFailure(owner, Failure.SERVER_CONNECTING, Stage.MOJANG_PROOF);
				return false;
			}
		}
		long started = System.nanoTime();
		Failure joinFailure;
		boolean sameConnection;
		try {
			joinFailure = joinMinecraftSession(mc, owner.profileId(), accessToken, serverId);
		} finally {
			sameConnection = CONNECTION_GATE.finishProof(connectionGeneration);
		}
		synchronized (LOCK) {
			if (!ownsLocked(owner)) return false;
			if (joinFailure != Failure.NONE) {
				long delay = joinFailure == Failure.INVALID_CREDENTIALS
					? CREDENTIAL_BACKOFF.recordInvalid(SessionAuthPolicy.credentialKey(owner.profileId(), accessToken))
					: MOJANG_COOLDOWN_MILLIS;
				pauseAuth(joinFailure, delay);
				diagnostic = new Event(Stage.MOJANG_PROOF, joinFailure.name(), -1,
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), 1, Retry.STOPPED,
					SessionAuthProtocol.safeId(correlation), "unavailable");
				return false;
			}
			CREDENTIAL_BACKOFF.reset();
			pauseAuth(Failure.AUTH_COOLDOWN, MOJANG_COOLDOWN_MILLIS);
			if (!sameConnection) setFailure(owner, Failure.SERVER_CONNECTING, Stage.MOJANG_PROOF);
			return sameConnection;
		}
	}

	private static Failure joinMinecraftSession(Minecraft mc, UUID profileId, String accessToken, String serverId) {
		try {
			mc.services().sessionService().joinServer(profileId, accessToken, serverId);
			return Failure.NONE;
		} catch (InvalidCredentialsException exception) {
			return Failure.INVALID_CREDENTIALS;
		} catch (AuthenticationException | RuntimeException exception) {
			Throwable cause = exception;
			for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
				Failure category = classifyJoinFailure(String.valueOf(cause.getMessage()));
				if (category != Failure.JOIN_SERVER_FAILED) return category;
			}
			return Failure.JOIN_SERVER_FAILED;
		}
	}

	static Failure classifyJoinFailure(String detail) {
		String lower = detail.toLowerCase(Locale.ROOT);
		if (lower.contains("invalidcredentials")) return Failure.INVALID_CREDENTIALS;
		if (lower.contains("ratelimiter disallowed request") || lower.contains("rate limit")
			|| lower.contains("too many requests")) return Failure.MOJANG_RATE_LIMITED;
		return Failure.JOIN_SERVER_FAILED;
	}

	/** Called at connection start, before vanilla schedules authentication. Never waits for I/O. */
	public static void onConnectionStarting() {
		if (CONNECTION_GATE.connecting()) {
			BetterPV.LOGGER.debug("Minecraft connection started with a BetterPV proof already in flight; abandoning its result");
		}
	}

	public static void onPlayInit(Object listener) {
		CONNECTION_GATE.expectPlay(listener);
	}

	public static void onPlayReady(Object listener) {
		CONNECTION_GATE.playReady(listener);
	}

	public static void onPlayDisconnect(Object listener) {
		CONNECTION_GATE.disconnected(listener);
	}

	private static long connectionGeneration(Minecraft client) {
		if (client.gui.screen() instanceof ConnectScreen || client.player == null || client.level == null
			|| client.getConnection() == null || !client.getConnection().isAcceptingMessages()) return -1L;
		return CONNECTION_GATE.permit(client.getConnection());
	}

	// Only a cold proof requested by a consumer waits for play readiness and the existing settle period.
	private static long awaitConnection(Minecraft client, AuthOwner owner) {
		long deadline = System.nanoTime() + CONNECTION_WAIT_NANOS;
		long expectedPlay = -1L;
		while (!Thread.currentThread().isInterrupted() && owns(owner)) {
			long remaining = deadline - System.nanoTime();
			if (remaining <= 0L) break;
			var readiness = CONNECTION_GATE.readiness();
			if (expectedPlay >= 0L && readiness.playGeneration() != expectedPlay) break;
			expectedPlay = readiness.playGeneration();
			long generation = readConnectionGeneration(client, Math.min(remaining, TimeUnit.SECONDS.toNanos(2)));
			if (generation >= 0L && (expectedPlay < 0L || generation == expectedPlay) && owns(owner)) return generation;
			remaining = deadline - System.nanoTime();
			if (remaining <= 0L) break;
			long wait = readiness.settlingNanos() > 0L ? Math.min(remaining, readiness.settlingNanos()) : remaining;
			try {
				readiness.changed().get(wait, TimeUnit.NANOSECONDS);
			} catch (java.util.concurrent.TimeoutException ignored) {
				// The next check is due at the settle boundary or the overall deadline.
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			} catch (java.util.concurrent.ExecutionException exception) {
				break;
			}
		}
		setFailure(owner, Failure.SERVER_CONNECTING, Stage.MOJANG_PROOF);
		return -1L;
	}

	private static long readConnectionGeneration(Minecraft client, long waitNanos) {
		try {
			return client.submit(() -> connectionGeneration(client)).get(waitNanos, TimeUnit.NANOSECONDS);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		} catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
			BetterPV.LOGGER.debug("BetterPV session proof deferred: client connection state unavailable");
		}
		return -1L;
	}

	/** Loom {@code runClient} default token. Real Microsoft sessions must still attempt joinServer. */
	static boolean looksLikeOfflineDevSession(String accessToken) {
		if (accessToken == null || accessToken.isBlank()) {
			return true;
		}
		return "FabricMC".equalsIgnoreCase(accessToken.trim());
	}

}
