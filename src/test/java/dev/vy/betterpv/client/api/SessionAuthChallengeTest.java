package dev.vy.betterpv.client.api;

import java.net.http.HttpHeaders;
import java.util.Map;
import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionAuthChallengeTest {
	private static final String NONCE = "ab".repeat(32);

	private static SessionAuthProtocol.Reply challenge(String id, String extra) {
		return new SessionAuthProtocol.Reply(200,
			"{\"success\":true,\"protocol\":3,\"expiresIn\":60,\"challengeId\":\"" + id + "\"" + extra + "}",
			HttpHeaders.of(Map.of(), (name, value) -> true));
	}

	@Test
	public void backendCannotChooseMojangValue() {
		var first = SessionAuthProtocol.parseChallenge(challenge("A".repeat(43), ""), "Fixture", "fixture-key", NONCE);
		var second = SessionAuthProtocol.parseChallenge(challenge("B".repeat(43), ",\"clientNonce\":\"evil\""), "Fixture", "fixture-key", NONCE);
		assertEquals("14d41cc2cdce4eb4f03f8b04c0ac5bd7d1e9a6af", first.serverId());
		assertEquals(first.serverId(), second.serverId());
		assertNotEquals(first.serverId(),
			SessionAuthProtocol.parseChallenge(challenge("A".repeat(43), ""), "Fixture", "fixture-key", "cd".repeat(32)).serverId());
		assertNotEquals(first.serverId(),
			SessionAuthProtocol.parseChallenge(challenge("A".repeat(43), ""), "Other", "fixture-key", NONCE).serverId());
		assertNotEquals(first.serverId(),
			SessionAuthProtocol.parseChallenge(challenge("A".repeat(43), ""), "Fixture", "other-key", NONCE).serverId());
		assertThrows(IllegalArgumentException.class, () -> SessionAuthProtocol.parseChallenge(
			challenge("A".repeat(43), ",\"serverId\":\"" + "f".repeat(40) + "\""), "Fixture", "fixture-key", NONCE));
	}

	@Test
	public void newProofsUseFreshClientNonces() {
		var nonces = new HashSet<String>();
		for (int index = 0; index < 128; index++) {
			String nonce = SessionAuthProtocol.newClientNonce();
			assertTrue(nonce.matches("[0-9a-f]{64}"));
			assertTrue(nonces.add(nonce));
		}
	}

	@Test
	public void rejectsLegacyOrMalformedChallenge() {
		for (String body : new String[] {
			"{\"success\":true,\"protocol\":2,\"expiresIn\":60,\"challengeId\":\"" + "A".repeat(43) + "\"}",
			"{\"success\":true,\"protocol\":3,\"expiresIn\":60,\"challengeId\":\"invalid\"}",
			"{\"success\":false,\"protocol\":3,\"expiresIn\":60,\"challengeId\":\"" + "A".repeat(43) + "\"}"
		}) {
			var reply = new SessionAuthProtocol.Reply(200, body, HttpHeaders.of(Map.of(), (name, value) -> true));
			assertThrows(IllegalArgumentException.class, () ->
				SessionAuthProtocol.parseChallenge(reply, "Fixture", "fixture-key", NONCE));
		}
	}
}
