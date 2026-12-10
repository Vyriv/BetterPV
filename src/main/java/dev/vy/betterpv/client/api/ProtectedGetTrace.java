package dev.vy.betterpv.client.api;

import dev.vy.betterpv.BetterPV;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.TimeUnit;

final class ProtectedGetTrace {
	private static final String TRACE_ID = SessionAuthProtocol.safeId(System.getProperty("betterpv.httpTraceId", ""));

	private ProtectedGetTrace() {}

	static void configure(HttpRequest.Builder request) {
		if (!"unavailable".equals(TRACE_ID)) request.header("X-BetterPV-Trace", TRACE_ID);
	}

	static void failure(HttpRequest request, int attempt, long started, String stage, IOException error) {
		BetterPV.LOGGER.warn("BetterPV protected GET stage={} route={} correlationId={} attempt={} elapsedMs={} exception={}",
			stage, request.uri().getPath().replaceFirst("/[0-9a-fA-F-]{32,36}$", "/:id")
				.replaceFirst("(?<=/hypixel/uuid)/[^/]+$", "/:name"),
			SessionAuthProtocol.safeId(request.headers().firstValue("X-BetterPV-Correlation-Id").orElse("")),
			attempt, elapsed(started), error.getClass().getSimpleName());
	}

	static void completed(HttpResponse<?> response, int attempt, long started) {
		if ("unavailable".equals(TRACE_ID)) return;
		BetterPV.LOGGER.info("BetterPV protected GET complete correlationId={} serverRequestId={} attempt={} elapsedMs={} version={} status={}",
			SessionAuthProtocol.safeId(response.request().headers().firstValue("X-BetterPV-Correlation-Id").orElse("")),
			ProtectedGet.serverRequestId(response), attempt, elapsed(started), response.version(), response.statusCode());
	}

	private static long elapsed(long started) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
	}
}
