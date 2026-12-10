package dev.vy.betterpv.client.api;

import java.net.URI;
import net.fabricmc.loader.api.FabricLoader;

public final class BetterPvApiEndpoint {
	private static final URI PRODUCTION = URI.create("https://api.vyriv.dev");

	private BetterPvApiEndpoint() {}

	public static URI base() {
		return RuntimeEndpoint.BASE;
	}

	static URI select(boolean development) {
		if (!development) return PRODUCTION;
		String override = System.getProperty("betterpv.devApi");
		if (override == null) return PRODUCTION;
		URI endpoint = URI.create(override);
		if (!"https".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost()) || endpoint.getPort() <= 0
			|| endpoint.getRawUserInfo() != null || !endpoint.getRawPath().isEmpty()
			|| endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
			throw new IllegalArgumentException("BetterPV development API must be a loopback HTTPS origin with an explicit port");
		}
		return endpoint;
	}

	private static final class RuntimeEndpoint {
		private static final URI BASE = select(System.getProperty("betterpv.devApi") != null
			&& FabricLoader.getInstance().isDevelopmentEnvironment());
	}
}
