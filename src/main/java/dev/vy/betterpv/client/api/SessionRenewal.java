package dev.vy.betterpv.client.api;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class SessionRenewal {
	private static final long[] RETRY_MILLIS = {10_000L, 15_000L, 20_000L};
	final UUID operationId = UUID.randomUUID();
	int attempts;
	long retryAt;
	boolean deliveryUncertain;

	boolean maySend(long now) { return attempts == 0 || retryAt - now <= 0L; }

	void defer(SessionAuthPolicy.RenewOutcome outcome, long retryAfterMillis, long now, long grantDeadline) {
		deliveryUncertain |= switch (outcome) {
			case NO_RESPONSE, INCOMPLETE, INTERRUPTED, SERVER_UNAVAILABLE -> true;
			default -> false;
		};
		if (outcome == SessionAuthPolicy.RenewOutcome.CONFLICT) {
			retryAt = grantDeadline;
			return;
		}
		boolean transientFailure = switch (outcome) {
			case RATE_LIMITED, CONTENTION, SERVER_UNAVAILABLE, NO_RESPONSE, INCOMPLETE -> true;
			default -> false;
		};
		long base = transientFailure && attempts <= RETRY_MILLIS.length ? RETRY_MILLIS[attempts - 1]
			: outcome == SessionAuthPolicy.RenewOutcome.CLOCK ? 30_000L : 60_000L;
		long delay = ProtectedGet.retryDelayMillis(base, retryAfterMillis);
		long usable = Math.max(0L, grantDeadline - now);
		long delayNanos = TimeUnit.MILLISECONDS.toNanos(delay);
		retryAt = now + Math.min(usable, delayNanos);
	}
}
