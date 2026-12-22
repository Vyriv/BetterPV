package dev.vy.betterpv.client.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Locale;
import java.util.Set;
import com.google.gson.JsonParser;
import dev.vy.betterpv.http.VyrivHttp;
import java.util.UUID;

/** Session auth decisions, kept free of Minecraft state so long sessions can be simulated in tests. */
final class SessionAuthPolicy {
	private static final long[] INVALID_CREDENTIALS_BACKOFF_MILLIS = {60_000L, 300_000L, 900_000L, 1_800_000L};
	private static final Set<String> CAUSES = Set.of("unauthorized", "session_reauth_required", "session_refresh_rejected",
		"session_revoked_or_expired", "renewal_operation_mismatch", "access_restricted", "session_access_denied",
		"auth_upgrade_required", "request_timestamp_out_of_window", "request_replayed", "invalid_request_proof",
		"invalid_auth_request", "invalid_public_key", "challenge_invalid_or_expired", "rate_limited",
		"session_auth_unavailable", "access_check_unavailable", "minecraft_session_invalid", "mojang_unavailable");


	enum RenewOutcome {
		RENEWED, GRANT_ENDED, BLOCKED, CONFLICT, UNSUPPORTED, CLOCK, PROOF_REJECTED,
		RATE_LIMITED, CONTENTION, SERVER_UNAVAILABLE, NO_RESPONSE, INCOMPLETE, INTERRUPTED
	}

	private SessionAuthPolicy() {}

	static String responseCause(String body) {
		try {
			String reason = JsonParser.parseString(body).getAsJsonObject().get("cause").getAsString().toLowerCase(Locale.ROOT);
			return CAUSES.contains(reason) ? reason : "unknown";
		} catch (RuntimeException invalid) {
			return "unknown";
		}
	}

	static String responseCause(int status, String body) {
		String cause = responseCause(body);
		return "unknown".equals(cause) && VyrivHttp.restrictionMessage(status, body) != null
			? "access_restricted" : cause;
	}

	static RenewOutcome classifyRenewal(SessionAuthProtocol.Attempt attempt) {
		if (attempt.reply() == null) return switch (attempt.delivery()) {
			case INCOMPLETE -> RenewOutcome.INCOMPLETE;
			case INTERRUPTED -> RenewOutcome.INTERRUPTED;
			default -> RenewOutcome.NO_RESPONSE;
		};
		var reply = attempt.reply();
		if (reply.successful()) return RenewOutcome.RENEWED;
		String cause = reply.cause();
		int status = reply.status();
		if (status == 404 || status == 405 || status == 426) return RenewOutcome.UNSUPPORTED;
		if (status == 429) return RenewOutcome.RATE_LIMITED;
		if (status == 409) return RenewOutcome.CONFLICT;
		if (status == 503 && reply.retryAfterMillis() > 0L) return RenewOutcome.CONTENTION;
		if (ProtectedGet.isTransient(status) || status >= 500) return RenewOutcome.SERVER_UNAVAILABLE;
		if ("request_timestamp_out_of_window".equals(cause)) return RenewOutcome.CLOCK;
		if ("session_revoked_or_expired".equals(cause) || "session_reauth_required".equals(cause)
			|| "session_refresh_rejected".equals(cause)) return RenewOutcome.GRANT_ENDED;
		if (status == 403) return RenewOutcome.BLOCKED;
		return RenewOutcome.PROOF_REJECTED;
	}

	/** In-memory identity for one launcher login. Never logged or sent anywhere. */
	static String credentialKey(UUID profileId, String accessToken) {
		if (profileId == null || accessToken == null || accessToken.isBlank()) return null;
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest((profileId + "\n" + accessToken).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	/** Escalating pause after Mojang rejects a login, reset when the account or token changes. */
	static final class CredentialBackoff {
		private String key;
		private int failures;

		long recordInvalid(String credentialKey) {
			if (!Objects.equals(key, credentialKey)) {
				key = credentialKey;
				failures = 0;
			}
			long delay = INVALID_CREDENTIALS_BACKOFF_MILLIS[Math.min(failures, INVALID_CREDENTIALS_BACKOFF_MILLIS.length - 1)];
			failures++;
			return delay;
		}

		boolean appliesTo(String credentialKey) {
			return key != null && key.equals(credentialKey);
		}

		int failures() {
			return failures;
		}

		void reset() {
			key = null;
			failures = 0;
		}
	}
}
