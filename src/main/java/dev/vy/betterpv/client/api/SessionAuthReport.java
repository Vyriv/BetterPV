package dev.vy.betterpv.client.api;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class SessionAuthReport {
	enum Stage { CHALLENGE, MOJANG_PROOF, EXCHANGE, RENEWAL, RESOURCE, LOCAL }
	enum Retry { NOT_APPLICABLE, RETAINED_FOR_LATER, STOPPED, ROTATED, RECOVERED }

	record Event(Stage stage, String reason, int status, long elapsedMillis, int attempt, Retry retry,
		String correlationId, String serverRequestId) {
		static Event attempt(Stage stage, String reason, SessionAuthProtocol.Attempt result, int attempt, Retry retry, String correlation) {
			return new Event(stage, reason, result.status(), result.elapsedMillis(), attempt, retry,
				SessionAuthProtocol.safeId(correlation), result.serverId());
		}

		static Event local(Stage stage, BetterPvSessionAuth.Failure reason) {
			return new Event(stage, reason.name(), -1, -1L, 0, Retry.NOT_APPLICABLE, "unavailable", "unavailable");
		}
	}

	private SessionAuthReport() {}

	static String format(String mod, String minecraft, BetterPvSessionAuth.Failure failure, Event event,
		SessionAuthProtocol.Credentials credentials, boolean accessRejected, SessionRenewal renewal,
		boolean recoveredDuringGrant, long now, long uptimeMillis) {
		String access = credentials == null ? "unavailable" : accessRejected ? "rejected" : validity(credentials.accessDeadline(), now);
		String grant = credentials == null ? "unavailable" : validity(credentials.grantDeadline(), now);
		String age = credentials == null ? "unavailable" : seconds(now - credentials.authenticatedAtNanos());
		String recovery = credentials == null ? "unavailable" : credentials.recovered() ? "last credential pair recovered"
			: recoveredDuringGrant ? "a previous renewal response was recovered on this grant" : "no recovered response on this grant";
		if (renewal != null && renewal.deliveryUncertain) recovery = "delivery uncertain; original operation retained";
		return "BetterPV authentication report"
			+ "\nBetterPV: " + mod + "\nMinecraft: " + minecraft + "\nProtocol: V3"
			+ "\nFailure: " + label(failure.name())
			+ "\nStage: " + (event == null ? "unavailable" : label(event.stage().name()))
			+ "\nReason: " + (event == null ? "unavailable" : label(event.reason()))
			+ "\nHTTP status: " + (event == null || event.status() < 0 ? "unavailable" : event.status())
			+ "\nRequest elapsed: " + (event == null || event.elapsedMillis() < 0 ? "unavailable" : event.elapsedMillis() + " ms")
			+ "\nAttempt: " + (event == null || event.attempt() == 0 ? "unavailable" : event.attempt())
			+ "\nRetry outcome: " + (event == null ? "unavailable" : label(event.retry().name()))
			+ "\nAccess: " + access + "\nGrant: " + grant + "\nSession age: " + age
			+ "\nGame uptime: " + TimeUnit.MILLISECONDS.toSeconds(uptimeMillis) + " s"
			+ "\nRenewal: " + (renewal == null ? "no pending operation" : "pending, " + renewal.attempts + " attempted")
			+ "\nRecovery: " + recovery
			+ "\nClient correlation ID: " + (event == null ? "unavailable" : event.correlationId())
			+ "\nServer request ID: " + (event == null ? "unavailable" : event.serverRequestId());
	}

	private static String validity(long deadline, long now) {
		return deadline - now <= 0L ? "expired" : "valid for " + seconds(deadline - now);
	}

	private static String seconds(long nanos) {
		return TimeUnit.NANOSECONDS.toSeconds(Math.max(0L, nanos)) + " s";
	}

	private static String label(String name) { return name.toLowerCase(Locale.ROOT).replace('_', ' '); }
}
