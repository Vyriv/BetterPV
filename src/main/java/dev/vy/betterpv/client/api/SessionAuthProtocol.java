package dev.vy.betterpv.client.api;

import dev.vy.betterpv.http.VyrivHttp;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

final class SessionAuthProtocol {
	static final String ACCESS = "BetterPV-V3-Access";
	static final String RENEWAL = "BetterPV-V3-Renewal";
	private static final String AUTH_PATH = "/hypixel/auth/v3";
	private static final Duration TIMEOUT = Duration.ofSeconds(12);
	private static final int MAX_RESPONSE_BYTES = 8_192;
	private static final long MAX_GRANT_SECONDS = TimeUnit.DAYS.toSeconds(7);
	private static final Pattern UUID_HEADER = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
	private static final Pattern BASE64URL = Pattern.compile("[A-Za-z0-9_-]+");
	private static final Pattern JWT = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
	private static final SecureRandom RANDOM = new SecureRandom();

	interface Transport {
		Reply send(HttpRequest request) throws IOException, InterruptedException;
	}

	interface Signer {
		String sign(String transcript) throws Exception;
	}

	enum Delivery { RESPONSE, TIMEOUT, INTERRUPTED, INCOMPLETE, NETWORK }

	record Reply(int status, String body, HttpHeaders headers, HttpResponse<?> response) {
		Reply(int status, String body, HttpHeaders headers) { this(status, body, headers, null); }
		static Reply from(HttpResponse<String> response) {
			return new Reply(response.statusCode(), response.body(), response.headers(), response);
		}

		boolean successful() { return status >= 200 && status < 300; }
		String cause() { return SessionAuthPolicy.responseCause(status, body); }
		long retryAfterMillis() { return ProtectedGet.retryAfterMillis(headers); }
		String serverId() { return safeId(headers.firstValue("X-Request-ID").orElse("")); }
		@Override public String toString() { return "Reply[status=" + status + "]"; }
	}

	record Attempt(Reply reply, Delivery delivery, long startedNanos, long finishedNanos, long wallMillis,
		HttpResponse.ResponseInfo incompleteResponse) {
		Attempt(Reply reply, Delivery delivery, long startedNanos, long finishedNanos, long wallMillis) {
			this(reply, delivery, startedNanos, finishedNanos, wallMillis, null);
		}

		long elapsedMillis() { return TimeUnit.NANOSECONDS.toMillis(finishedNanos - startedNanos); }
		int status() { return reply != null ? reply.status() : incompleteResponse != null ? incompleteResponse.statusCode() : -1; }
		String serverId() {
			return reply != null ? reply.serverId() : incompleteResponse == null ? "unavailable"
				: safeId(incompleteResponse.headers().firstValue("X-Request-ID").orElse(""));
		}
		long retryAfterMillis() {
			return reply != null ? reply.retryAfterMillis() : incompleteResponse == null ? 0L
				: ProtectedGet.retryAfterMillis(incompleteResponse.headers());
		}
	}

	private static final class DeliveryFailure extends IOException {
		private final Delivery delivery;
		private final HttpResponse.ResponseInfo response;

		DeliveryFailure(Delivery delivery, HttpResponse.ResponseInfo response) {
			super(delivery.name());
			this.delivery = delivery;
			this.response = response;
		}
	}

	record Challenge(String id, String clientNonce, String serverId) {}

	record Proof(String scheme, String credential, String timestamp, String nonce, String signature, String correlation, String build) {
		HttpRequest.Builder apply(HttpRequest.Builder builder) {
			return builder.header("Authorization", scheme + " " + credential)
				.header("X-BetterPV-Timestamp", timestamp).header("X-BetterPV-Nonce", nonce)
				.header("X-BetterPV-Signature", signature)
				.setHeader("X-BetterPV-Build", build).setHeader("X-BetterPV-Correlation-ID", correlation);
		}
		@Override public String toString() { return "Proof[redacted]"; }
	}

	record Credentials(String access, String renewal, String publicKey, long accessDeadline, long grantDeadline,
		long grantExpiresAt, long authTime, long authenticatedAtNanos, boolean recovered) {
		boolean hasAccess(long now) { return accessDeadline - now > TimeUnit.SECONDS.toNanos(5); }
		boolean canRenew(long now) { return grantDeadline - now > 0L; }
		@Override public String toString() { return "Credentials[redacted]"; }
	}

	private final URI base;
	private final String build;
	private final LongSupplier monotonicClock;
	private final AuthClock clock;

	SessionAuthProtocol(URI base, String build) {
		this(base, build, System::nanoTime, Clock.systemUTC());
	}

	SessionAuthProtocol(URI base, String build, LongSupplier monotonicClock, InstantSource wallClock) {
		this.base = base;
		this.build = build;
		this.monotonicClock = monotonicClock;
		this.clock = new AuthClock(wallClock, monotonicClock);
	}

	long nowNanos() { return monotonicClock.getAsLong(); }

	static String newClientNonce() {
		byte[] random = new byte[32];
		RANDOM.nextBytes(random);
		return HexFormat.of().formatHex(random);
	}

	HttpRequest challenge(String username, String publicKey, String clientNonce, String correlation) {
		var data = new JsonObject();
		data.addProperty("username", username);
		data.addProperty("publicKey", publicKey);
		data.addProperty("clientNonce", clientNonce);
		return post("/challenge", correlation, data).build();
	}

	static Challenge parseChallenge(Reply reply, String username, String publicKey, String clientNonce) {
		var root = responseObject(reply);
		String id = string(root, "challengeId");
		if (id.length() != 43 || !BASE64URL.matcher(id).matches() || root.has("serverId")
			|| integer(root, "expiresIn") != 60L) throw invalid();
		// Every input to the Mojang value comes from this client.
		String serverId = sha256(String.join("\n", "api.vyriv.dev/betterpv/mojang/v1", username, publicKey, clientNonce)
			.getBytes(StandardCharsets.UTF_8)).substring(0, 40);
		return new Challenge(id, clientNonce, serverId);
	}

	HttpRequest exchange(Challenge challenge, String username, String publicKey, Signer signer, String correlation)
		throws Exception {
		var data = new JsonObject();
		data.addProperty("challengeId", challenge.id());
		data.addProperty("username", username);
		data.addProperty("clientNonce", challenge.clientNonce());
		data.addProperty("publicKey", publicKey);
		data.addProperty("signature", signer.sign(String.join("\n", "betterpv-auth-v3-client-nonce", challenge.id(), username,
			challenge.serverId(), publicKey)));
		return post("", correlation, data).build();
	}

	HttpRequest renewal(UUID owner, String credential, UUID operation, String correlation, Signer signer) throws Exception {
		var data = new JsonObject();
		String account = undashed(owner);
		data.addProperty("operationId", operation.toString());
		data.addProperty("minecraftUuid", account);
		var builder = post("/refresh", correlation, data);
		return sign("POST", base.resolve(AUTH_PATH + "/refresh"), RENEWAL, credential, correlation, signer,
			operation.toString(), account).apply(builder).build();
	}

	Proof access(URI uri, String credential, String correlation, Signer signer) throws Exception {
		if (!base.getScheme().equalsIgnoreCase(uri.getScheme()) || !Objects.equals(base.getHost(), uri.getHost())
			|| base.getPort() != uri.getPort() || uri.getUserInfo() != null) throw new IllegalArgumentException("Invalid authentication destination");
		return sign("GET", uri, ACCESS, credential, correlation, signer);
	}

	private HttpRequest.Builder post(String suffix, String correlation, JsonObject data) {
		data.addProperty("protocol", 3);
		return VyrivHttp.request(base.resolve(AUTH_PATH + suffix)).timeout(TIMEOUT)
			.header("Content-Type", "application/json").header("Accept", "application/json")
			.header("X-BetterPV-Build", build).setHeader("X-BetterPV-Correlation-ID", correlation)
			.POST(HttpRequest.BodyPublishers.ofString(data.toString()));
	}

	private Proof sign(String method, URI uri, String scheme, String credential,
		String correlation, Signer signer, String... renewalFields) throws Exception {
		String timestamp = Long.toString(Math.floorDiv(clock.millis(), 1000L));
		byte[] random = new byte[18];
		RANDOM.nextBytes(random);
		String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
		String target = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
		String domain = scheme.equals(ACCESS) ? "betterpv-access-v3" : "betterpv-renewal-v3";
		String hash = sha256(credential.getBytes(StandardCharsets.UTF_8));
		String transcript = String.join("\n", domain, method, target, timestamp, nonce, hash);
		if (renewalFields.length != 0) transcript += "\n" + String.join("\n", renewalFields);
		return new Proof(scheme, credential, timestamp, nonce, signer.sign(transcript), correlation, build);
	}

	Attempt send(HttpRequest request, Transport transport) {
		long started = nowNanos();
		Reply reply = null;
		Delivery delivery = Delivery.RESPONSE;
		HttpResponse.ResponseInfo incompleteResponse = null;
		try {
			reply = transport.send(request);
		} catch (DeliveryFailure failure) {
			delivery = failure.delivery;
			incompleteResponse = failure.response;
		} catch (HttpTimeoutException exception) {
			delivery = Delivery.TIMEOUT;
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			delivery = Delivery.INTERRUPTED;
		} catch (IOException exception) {
			delivery = exception instanceof java.io.EOFException || exception.getCause() instanceof java.io.EOFException
				? Delivery.INCOMPLETE : Delivery.NETWORK;
		}
		long finished = nowNanos();
		if (reply != null && reply.response() != null && reply.successful()) clock.observe(reply.response(), started, finished);
		return new Attempt(reply, delivery, started, finished, clock.millis(), incompleteResponse);
	}

	boolean correctClock(Attempt attempt) {
		return attempt.reply() != null && attempt.reply().status() == 401 && attempt.reply().response() != null
			&& clock.observe(attempt.reply().response(), attempt.startedNanos(), attempt.finishedNanos());
	}

	boolean correctResourceClock(HttpResponse<?> response, long elapsedMillis) {
		long finished = nowNanos();
		return clock.observe(response, finished - TimeUnit.MILLISECONDS.toNanos(elapsedMillis), finished);
	}

	static Reply sendHttp(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
		var headers = new AtomicReference<HttpResponse.ResponseInfo>();
		var bodyHandler = VyrivHttp.restrictionAware(HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), MAX_RESPONSE_BYTES));
		var response = client.sendAsync(request, info -> {
			headers.set(info);
			return bodyHandler.apply(info);
		});
		try {
			return Reply.from(response.get(request.timeout().orElse(TIMEOUT).toNanos(), TimeUnit.NANOSECONDS));
		} catch (TimeoutException timeout) {
			response.cancel(true);
			throw new DeliveryFailure(Delivery.TIMEOUT, headers.get());
		} catch (InterruptedException interrupted) {
			response.cancel(true);
			Thread.currentThread().interrupt();
			throw new DeliveryFailure(Delivery.INTERRUPTED, headers.get());
		} catch (ExecutionException failure) {
			if (headers.get() != null) throw new DeliveryFailure(Delivery.INCOMPLETE, headers.get());
			if (failure.getCause() instanceof IOException network) throw network;
			throw new IOException("Authentication request failed", failure.getCause());
		}
	}

	static Credentials parseCredentials(Attempt attempt, UUID account, String publicKey, Credentials previous) {
		var root = responseObject(attempt.reply());
		String access = string(root, "accessToken");
		String renewal = string(root, "renewalToken");
		long accessExpiry = integer(root, "accessExpiresAt");
		long grantExpiry = integer(root, "grantExpiresAt");
		long accessRemaining = integer(root, "accessExpiresIn");
		long grantRemaining = integer(root, "grantExpiresIn");
		boolean recovered = bool(root, "recovered");
		if (!ACCESS.equals(string(root, "accessTokenType")) || !RENEWAL.equals(string(root, "renewalTokenType"))
			|| access.length() > 2048 || !JWT.matcher(access).matches() || renewal.length() != 43
			|| !BASE64URL.matcher(renewal).matches() || accessRemaining < 0L || accessRemaining > 300L
			|| grantRemaining < 0L || grantRemaining > MAX_GRANT_SECONDS
			|| accessExpiry <= 0L || accessExpiry > grantExpiry || grantExpiry > 253402300799L
			|| (previous == null ? recovered : grantExpiry != previous.grantExpiresAt() || renewal.equals(previous.renewal()))) throw invalid();

		String[] parts = access.split("\\.");
		var header = decodeObject(parts[0]);
		var claims = decodeObject(parts[1]);
		long issued = integer(claims, "iat");
		long authTime = integer(claims, "authTime");
		if (!"betterpv-v3-access+jwt".equals(string(header, "typ")) || !"HS256".equals(string(header, "alg"))
			|| !"api.vyriv.dev".equals(string(claims, "iss")) || !"betterpv-hypixel-v3".equals(string(claims, "aud"))
			|| !"betterpv".equals(string(claims, "client")) || integer(claims, "tokenVersion") != 3L
			|| !undashed(account).equals(string(claims, "sub")) || integer(claims, "exp") != accessExpiry
			|| !publicKey.equals(string(claims, "publicKey"))
			|| !sha256(Base64.getUrlDecoder().decode(publicKey)).equals(string(claims.getAsJsonObject("cnf"), "jkt"))
			|| authTime <= 0L || authTime > issued || issued >= accessExpiry || accessExpiry - issued > 300L
			|| grantExpiry - authTime > MAX_GRANT_SECONDS || (previous != null && authTime != previous.authTime())) throw invalid();

		long accessDeadline = deadline(attempt, accessExpiry, Math.min(accessExpiry - issued, accessRemaining));
		long grantDeadline = deadline(attempt, grantExpiry, grantRemaining);
		if (previous != null && previous.grantDeadline() - grantDeadline < 0L) grantDeadline = previous.grantDeadline();
		if (grantDeadline - accessDeadline < 0L) accessDeadline = grantDeadline;
		long age = Math.max(0L, Math.min(MAX_GRANT_SECONDS * 1000L, attempt.wallMillis() - authTime * 1000L));
		long authenticated = previous == null ? attempt.finishedNanos() - TimeUnit.MILLISECONDS.toNanos(age) : previous.authenticatedAtNanos();
		return new Credentials(access, renewal, publicKey, accessDeadline, grantDeadline, grantExpiry, authTime, authenticated, recovered);
	}

	private static long deadline(Attempt attempt, long absoluteSeconds, long remainingSeconds) {
		long fromAbsolute = Math.max(0L, absoluteSeconds * 1000L - attempt.wallMillis());
		long transit = attempt.finishedNanos() - attempt.startedNanos();
		long fromRelative = TimeUnit.SECONDS.toNanos(remainingSeconds) - transit;
		return attempt.finishedNanos() + Math.max(0L, Math.min(fromRelative, TimeUnit.MILLISECONDS.toNanos(fromAbsolute)));
	}

	private static JsonObject responseObject(Reply reply) {
		var root = JsonParser.parseString(reply.body()).getAsJsonObject();
		if (!bool(root, "success") || integer(root, "protocol") != 3L) throw invalid();
		return root;
	}

	private static JsonObject decodeObject(String value) {
		return JsonParser.parseString(new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)).getAsJsonObject();
	}

	private static String string(JsonObject root, String field) {
		var value = root.get(field);
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw invalid();
		return value.getAsString();
	}

	private static long integer(JsonObject root, String field) {
		var value = root.get(field);
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw invalid();
		return Long.parseLong(value.getAsString());
	}

	private static boolean bool(JsonObject root, String field) {
		var value = root.get(field);
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw invalid();
		return value.getAsBoolean();
	}

	private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid V3 auth response"); }

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	static String safeId(String value) {
		return UUID_HEADER.matcher(value).matches() ? value.toLowerCase(Locale.ROOT) : "unavailable";
	}

	private static String undashed(UUID id) { return id.toString().replace("-", ""); }
}
