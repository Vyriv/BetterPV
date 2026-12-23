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


	@Test
	public void serverClockCorrectionSurvivesWallClockChangeAndRecoversAfterPause() {
		var wall = new java.util.concurrent.atomic.AtomicLong(1_800_000_000_000L);
		var nano = new java.util.concurrent.atomic.AtomicLong(0L);
		var clock = new AuthClock(() -> java.time.Instant.ofEpochMilli(wall.get()), nano::get);
		long server = wall.get() - 120_000L;
		assertTrue(clock.calibrate(server, 0L, 0L));
		assertEquals(server, clock.millis());
		wall.addAndGet(3_600_000L);
		nano.addAndGet(1_000_000_000L);
		assertEquals(server + 1000L, clock.millis());
		// Simulate suspension on a platform where the monotonic clock pauses.
		assertTrue(clock.calibrate(server + 60_000L, nano.get(), nano.get()));
		assertEquals(server + 60_000L, clock.millis());
		assertFalse(clock.calibrate(server + 60_000L, nano.get(), nano.get()));
	}

	@Test
	public void clockRejectsExcessiveOffsetAndSlowSamples() {
		long local = 1_800_000_000_000L;
		var clock = new AuthClock(() -> java.time.Instant.ofEpochMilli(local), () -> 0L);
		assertFalse(clock.calibrate(local + 86_400_001L, 0L, 0L));
		assertFalse(clock.calibrate(local - 86_400_001L, 0L, 0L));
		assertFalse(clock.calibrate(local + 60_000L, 0L, 11_000_000_000L));
		assertEquals(local, clock.millis());
		assertTrue(clock.calibrate(local + 60_000L, 0L, 0L));
		assertEquals(local + 60_000L, clock.millis());
	}


	@Test
	public void timeSamplesRequireFreshProductionHttpsResponse() throws Exception {
		long local = 1_800_000_000_000L;
		var clock = new AuthClock(() -> java.time.Instant.ofEpochMilli(local), () -> 0L);
		long server = local + 120_000L;
		String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
			java.time.Instant.ofEpochMilli(server).atZone(java.time.ZoneOffset.UTC));
		var header = java.util.Map.of("Date", java.util.List.of(date));
		assertFalse(clock.observe(timeResponse("http://api.vyriv.dev", true, header), 0L, 0L));
		assertFalse(clock.observe(timeResponse("https://example.com", true, header), 0L, 0L));
		assertFalse(clock.observe(timeResponse("https://api.vyriv.dev", false, header), 0L, 0L));
		assertFalse(clock.observe(timeResponse("https://api.vyriv.dev", true,
			java.util.Map.of("Date", java.util.List.of(date, date))), 0L, 0L));
		assertFalse(clock.observe(timeResponse("https://api.vyriv.dev", true,
			java.util.Map.of("Date", java.util.List.of(date), "Age", java.util.List.of("5"))), 0L, 0L));
		assertEquals(local, clock.millis());
		assertTrue(clock.observe(timeResponse("https://api.vyriv.dev", true, header), 0L, 0L));
		assertEquals(server, clock.millis());
	}

	private static java.net.http.HttpResponse<?> timeResponse(String origin, boolean tls,
		java.util.Map<String, java.util.List<String>> headers) throws Exception {
		var uri = java.net.URI.create(origin + "/hypixel/auth/v3/refresh");
		var request = java.net.http.HttpRequest.newBuilder(uri).build();
		var session = javax.net.ssl.SSLContext.getDefault().createSSLEngine().getSession();
		return (java.net.http.HttpResponse<?>) java.lang.reflect.Proxy.newProxyInstance(
			java.net.http.HttpResponse.class.getClassLoader(), new Class<?>[] {java.net.http.HttpResponse.class},
			(proxy, method, args) -> switch (method.getName()) {
				case "uri" -> uri;
				case "request" -> request;
				case "previousResponse" -> java.util.Optional.empty();
				case "sslSession" -> tls ? java.util.Optional.of(session) : java.util.Optional.empty();
				case "headers" -> java.net.http.HttpHeaders.of(headers, (name, value) -> true);
				default -> throw new UnsupportedOperationException(method.getName());
			});
	}


	@Test
	public void persistentClockFailuresBackOffWithoutDiscardingRenewalOperation() {
		var renewal = new SessionRenewal();
		var operation = renewal.operationId;
		long now = 0L;
		long grant = java.util.concurrent.TimeUnit.HOURS.toNanos(2);
		for (long minimum : new long[] {300, 600, 1200, 1800}) {
			renewal.attempts++;
			renewal.defer(SessionAuthPolicy.RenewOutcome.CLOCK, 0L, now, grant);
			assertFalse(renewal.maySend(now));
			assertTrue(renewal.retryAt - now >= java.util.concurrent.TimeUnit.SECONDS.toNanos(minimum));
			assertEquals(operation, renewal.operationId);
			now = renewal.retryAt;
			assertTrue(renewal.maySend(now));
		}
	}

	@Test
	public void correctedRenewalSignsNewTimestampAndNonceForSameOperation() throws Exception {
		long local = 1_800_000_000_000L;
		long server = local + 120_000L;
		var protocol = new SessionAuthProtocol(java.net.URI.create("https://api.vyriv.dev"), "test",
			() -> 0L, () -> java.time.Instant.ofEpochMilli(local));
		var owner = java.util.UUID.randomUUID();
		var operation = java.util.UUID.randomUUID();
		var first = protocol.renewal(owner, "credential", operation, "first", transcript -> "signature");
		String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
			java.time.Instant.ofEpochMilli(server).atZone(java.time.ZoneOffset.UTC));
		var response = timeResponse("https://api.vyriv.dev", true, java.util.Map.of("Date", java.util.List.of(date)));
		var reply = new SessionAuthProtocol.Reply(401, "{\"cause\":\"request_timestamp_out_of_window\"}", response.headers(), response);
		var rejected = new SessionAuthProtocol.Attempt(reply, SessionAuthProtocol.Delivery.RESPONSE, 0L, 0L, local);
		assertTrue(protocol.correctClock(rejected));
		var second = protocol.renewal(owner, "credential", operation, "second", transcript -> "signature");
		assertEquals(Long.toString(server / 1000L), second.headers().firstValue("X-BetterPV-Timestamp").orElseThrow());
		assertNotEquals(first.headers().firstValue("X-BetterPV-Timestamp"), second.headers().firstValue("X-BetterPV-Timestamp"));
		assertNotEquals(first.headers().firstValue("X-BetterPV-Nonce"), second.headers().firstValue("X-BetterPV-Nonce"));
		assertFalse(protocol.correctClock(rejected));
	}
}
