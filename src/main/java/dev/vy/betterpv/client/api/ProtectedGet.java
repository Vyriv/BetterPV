package dev.vy.betterpv.client.api;

import dev.vy.betterpv.http.VyrivHttp;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;

/** Retry rules for idempotent, signed GET requests. */
public final class ProtectedGet {
	private ProtectedGet() {}

	public static final class Failure extends IOException {
		public enum Kind { AUTHENTICATION_PENDING, TRANSIENT, PERSISTENT, RATE_LIMITED }

		private final long retryAfterMillis;
		private final Kind kind;

		public Failure(String message, Kind kind, long retryAfterMillis) {
			super(message);
			this.kind = kind;
			this.retryAfterMillis = retryAfterMillis;
		}

		public long retryAfterMillis() {
			return retryAfterMillis;
		}

		public Kind kind() { return kind; }
	}

	public static String loadCatalog(URI uri, Duration timeout, BetterPvSessionAuth.RequestScope scope)
		throws IOException, InterruptedException {
		var response = send(uri, timeout, scope);
		if (response.statusCode() >= 200 && response.statusCode() < 300) return response.body();
		int status = response.statusCode();
		Failure.Kind kind = status == 429 ? Failure.Kind.RATE_LIMITED
			: isTransient(status) ? Failure.Kind.TRANSIENT : Failure.Kind.PERSISTENT;
		var authFailure = BetterPvSessionAuth.resourceAuthFailure(response, SessionAuthPolicy.responseCause(status, response.body()));
		String message = authFailure == BetterPvSessionAuth.Failure.NONE ? "Catalog request failed" : authFailure.userMessage();
		throw new Failure(message + " (HTTP " + status + ") requestId=" + serverRequestId(response), kind, retryAfterMillis(response));
	}

	static HttpResponse<String> send(URI uri, Duration timeout, BetterPvSessionAuth.RequestScope scope)
		throws IOException, InterruptedException {
		return send(uri, timeout, scope, true);
	}

	static HttpResponse<String> send(URI uri, Duration timeout, BetterPvSessionAuth.RequestScope scope, boolean allowAuthentication)
		throws IOException, InterruptedException {
		String correlationId = UUID.randomUUID().toString();
		Budget budget = null;
		for (int attempt = 1; ; attempt++) {
			long rateLimit = BetterPvSessionAuth.resourceRateLimitMillis(scope);
			if (rateLimit > 0L) throw new Failure(rateLimitMessage(rateLimit), Failure.Kind.RATE_LIMITED, rateLimit);
			HttpRequest.Builder request = VyrivHttp.request(uri).GET();
			boolean signed = allowAuthentication ? BetterPvSessionAuth.applyAuthHeaders(request, uri, scope, budget, correlationId)
				: BetterPvSessionAuth.applyCachedAuthHeaders(request, uri, scope, correlationId);
			if (!signed) {
				throw new Failure("Authentication unavailable", Failure.Kind.AUTHENTICATION_PENDING,
					BetterPvSessionAuth.resourceAuthCooldownMillis(scope));
			}
			if (budget == null) {
				request.timeout(timeout);
				Duration window = timeout.plusSeconds(3);
				budget = new Budget(window, window, System::nanoTime);
			} else {
				if (!budget.canRetryAfter(0L)) throw new HttpTimeoutException("Protected GET retry budget exhausted");
				request.timeout(budget.attemptTimeout(timeout));
			}
			long started = System.nanoTime();
			ProtectedGetTrace.configure(request);
			HttpRequest signedRequest = request.build();
			HttpResponse<String> response;
			try {
				response = HypixelApiClient.http().send(signedRequest,
					VyrivHttp.restrictionAware(HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofString(), HypixelApiClient.MAX_RESPONSE_BYTES)));
			} catch (IOException exception) {
				ProtectedGetTrace.failure(signedRequest, attempt, started, "awaiting_response", exception);
				if (attempt == 1 && retryableTransport(exception) && budget.waitForRetry(scope, 0L)) continue;
				throw exception;
			}
			ProtectedGetTrace.completed(response, attempt, started);
			if (!BetterPvSessionAuth.isCurrent(scope)) throw new Failure("Authentication account changed", Failure.Kind.PERSISTENT, 0L);
			if (attempt == 1 && isTransient(response.statusCode()) && !localRateLimit(response)
				&& budget.waitForRetry(scope, retryAfterMillis(response))) continue;
			if (response.statusCode() == 401) {
				boolean recoverable = recoverUnauthorized(scope, response, response.body(),
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), attempt);
				if (allowAuthentication && attempt == 1 && recoverable && budget.canRetryAfter(0L)) continue;
			} else if (response.statusCode() == 403 || response.statusCode() == 426 || response.statusCode() == 429 || response.statusCode() >= 500) {
				BetterPvSessionAuth.handleResourceFailure(scope, response, response.body(),
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), attempt);
			} else if (response.statusCode() >= 200 && response.statusCode() < 300) {
				BetterPvSessionAuth.handleResourceSuccess(scope, response.request(), started);
			}
			return response;
		}
	}

	static String serverRequestId(HttpResponse<?> response) {
		return SessionAuthProtocol.safeId(response.headers().firstValue("X-Request-ID").orElse(""));
	}

	static boolean recoverUnauthorized(BetterPvSessionAuth.RequestScope scope, HttpResponse<?> response,
		String body, long elapsedMillis, int attempt) {
		if (!BetterPvSessionAuth.isCurrent(scope)) return false;
		String cause = BetterPvSessionAuth.unauthorizedCause(body);
		boolean invalidated = BetterPvSessionAuth.handleResourceFailure(scope, response, body, elapsedMillis, attempt);
		if (BetterPvSessionAuth.resourceAuthFailure(response, cause) == BetterPvSessionAuth.Failure.CLOCK_OUT_OF_SYNC)
			return invalidated;
		return BetterPvSessionAuth.resourceAuthFailure(response, cause) == BetterPvSessionAuth.Failure.AUTH_REJECTED
			&& BetterPvSessionAuth.invalidatesSession(cause)
			&& (invalidated || BetterPvSessionAuth.hasReplacement(scope, response.request()));
	}

	static boolean isTransient(int status) {
		return status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
	}

	static boolean localRateLimit(HttpResponse<?> response) {
		if (response.statusCode() != 429) return false;
		String scope = response.headers().firstValue("X-BetterPV-Rate-Limit").orElse("");
		return scope.equals("account") || scope.equals("ip");
	}

	static String rateLimitMessage(long waitMillis) {
		return waitMillis <= 0L ? "BetterPV profile requests are rate-limited. Try again shortly."
			: "BetterPV profile requests are rate-limited. Try again in "
				+ (1L + (waitMillis - 1L) / 1_000L) + "s.";
	}

	public static long retryDelayMillis(long baseMillis, long serverDelayMillis) {
		return Math.max(serverDelayMillis, baseMillis + ThreadLocalRandom.current().nextLong(baseMillis / 2L + 1L));
	}

	static long retryAfterMillis(HttpResponse<?> response) {
		return retryAfterMillis(response.headers());
	}

	static long retryAfterMillis(HttpHeaders headers) {
		String value = headers.firstValue("Retry-After").orElse("").trim();
		if (value.isEmpty()) return 0L;
		try {
			long seconds = Long.parseLong(value);
			return seconds <= 0L ? 0L : Math.min(seconds, Long.MAX_VALUE / 1000L) * 1000L;
		} catch (NumberFormatException ignored) {
			try {
				return Math.max(0L, ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
					.toInstant().toEpochMilli() - Instant.now().toEpochMilli());
			} catch (DateTimeParseException invalid) {
				return 0L;
			}
		}
	}

	static final class Budget {
		private static final long MIN_ATTEMPT_MILLIS = 1_000L;
		private final LongSupplier clock;
		private final long deadline;
		private final long retryDeadline;

		Budget(Duration duration, Duration retryWindow, LongSupplier clock) {
			this.clock = clock;
			long started = clock.getAsLong();
			deadline = started + duration.toNanos();
			retryDeadline = started + Math.min(duration.toNanos(), retryWindow.toNanos());
		}

		long remainingNanos(boolean retry) {
			return Math.max(0L, (retry ? retryDeadline : deadline) - clock.getAsLong());
		}

		boolean canRetryAfter(long delayMillis) {
			return TimeUnit.NANOSECONDS.toMillis(remainingNanos(true)) - delayMillis >= MIN_ATTEMPT_MILLIS;
		}

		Duration attemptTimeout(Duration normalTimeout) {
			return Duration.ofNanos(Math.min(normalTimeout.toNanos(), remainingNanos(true)));
		}

		boolean waitForRetry(BetterPvSessionAuth.RequestScope scope, long serverDelayMillis) throws InterruptedException {
			long delay = retryDelayMillis(200L, serverDelayMillis);
			if (delay > 2_000L || !canRetryAfter(delay) || !BetterPvSessionAuth.isCurrent(scope)) return false;
			Thread.sleep(delay);
			return canRetryAfter(0L) && BetterPvSessionAuth.isCurrent(scope);
		}
	}

	static boolean retryableTransport(IOException exception) {
		return !(exception instanceof HttpTimeoutException || exception instanceof HypixelApiClient.ResponseTooLarge);
	}

	static boolean retryableProfileTransport(IOException exception) {
		return !(exception instanceof HypixelApiClient.ResponseTooLarge
			|| exception instanceof javax.net.ssl.SSLHandshakeException);
	}
}
