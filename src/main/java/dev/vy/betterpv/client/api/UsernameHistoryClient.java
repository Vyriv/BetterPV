package dev.vy.betterpv.client.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.data.SoftDataFailure;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;

final class UsernameHistoryClient {
	private static final Duration TIMEOUT = Duration.ofSeconds(8);
	private static final String BROWSER_USER_AGENT =
		"Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

	private UsernameHistoryClient() {}

	static CompletableFuture<Optional<JsonArray>> load(UUID uuid, HttpClient http, Executor executor) {
		String dashed = uuid == null ? "" : uuid.toString();
		String undashed = dashed.replace("-", "");
		var laby = fetchPrimary(http, executor, dashed, "Laby", "https://laby.net/api/v3/user/" + dashed + "/names",
			UsernameHistoryClient::parseLaby);
		var crafty = fetchPrimary(http, executor, dashed, "Crafty", "https://api.crafty.gg/api/v2/players/" + dashed,
			UsernameHistoryClient::parseCrafty);
		return laby.thenCombine(crafty, (labyHistory, craftyHistory) -> {
			JsonArray history = merge(labyHistory, craftyHistory, () ->
				fetch(http, "Ashcon", undashed, "https://api.ashcon.app/mojang/v2/user/" + undashed,
					body -> normalize(array(body.getAsJsonObject(), "username_history"), false)));
			if (history.isEmpty()) return Optional.empty();
			BetterPV.LOGGER.info("Username history for {}: {} name(s)", undashed, history.size());
			return Optional.of(history);
		});
	}

	private static CompletableFuture<JsonArray> fetchPrimary(HttpClient http, Executor executor, String uuid, String provider,
		String url, Function<JsonElement, JsonArray> parse) {
		return CompletableFuture.supplyAsync(() -> uuid.isBlank() ? new JsonArray() : fetch(http, provider, uuid, url, parse), executor)
			.exceptionally(error -> {
				BetterPV.LOGGER.warn("{} name history future failed for {}", provider, uuid, error);
				return new JsonArray();
			});
	}

	private static JsonArray fetch(HttpClient http, String provider, String uuid, String url, Function<JsonElement, JsonArray> parse) {
		try {
			HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.timeout(TIMEOUT)
				.header("User-Agent", BROWSER_USER_AGENT)
				.header("Accept", "application/json")
				.GET()
				.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
			String body = response.body();
			if (response.statusCode() < 200 || response.statusCode() >= 300 || body == null || body.isBlank()
				|| provider.equals("Crafty") && body.trim().startsWith("<")) {
				return new JsonArray();
			}
			return parse.apply(JsonParser.parseString(body));
		} catch (IOException | InterruptedException exception) {
			BetterPV.LOGGER.warn("{} name history failed for {}", provider, uuid, exception);
			if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
			return new JsonArray();
		} catch (RuntimeException exception) {
			if (!SoftDataFailure.isSoft(exception)) throw exception;
			BetterPV.LOGGER.warn("{} name history parse failed for {}", provider, uuid, exception);
			return new JsonArray();
		}
	}

	static JsonArray parseLaby(JsonElement body) {
		if (body.isJsonArray()) return normalize(body.getAsJsonArray(), false);
		if (!body.isJsonObject()) return new JsonArray();
		JsonObject root = body.getAsJsonObject();
		JsonArray history = array(root, "username_history");
		return normalize(history != null ? history : array(root, "name_history"), false);
	}

	static JsonArray parseCrafty(JsonElement body) {
		JsonObject root = body.getAsJsonObject();
		JsonObject data = root.get("data") instanceof JsonObject nested ? nested : root;
		return normalize(array(data, "usernames"), true);
	}

	private static JsonArray normalize(JsonArray raw, boolean crafty) {
		JsonArray normalized = new JsonArray();
		if (raw == null) return normalized;
		for (JsonElement element : raw) {
			if (!(element instanceof JsonObject row)) continue;
			JsonElement hidden = row.get("hidden");
			if (crafty && hidden != null && hidden.isJsonPrimitive() && hidden.getAsBoolean()) continue;
			String name = text(row, "username", crafty ? null : "name");
			if (name.isBlank()) continue;
			String date = text(row, "changed_at", crafty ? null : "changedAt");
			JsonObject entry = new JsonObject();
			entry.addProperty("username", name);
			if (crafty ? primitive(row, "changed_at") : !date.isBlank()) entry.addProperty("changed_at", date);
			normalized.add(entry);
		}
		return normalized;
	}

	static JsonArray merge(JsonArray laby, JsonArray crafty, Supplier<JsonArray> fallback) {
		var records = new ArrayList<JsonObject>();
		var seen = new HashSet<String>();
		append(records, seen, laby);
		append(records, seen, crafty);
		if (records.isEmpty()) append(records, seen, fallback.get());
		records.sort(Comparator.comparing(record -> {
			String date = text(record, "changed_at", null);
			return date.isBlank() ? "" : date;
		}));
		JsonArray history = new JsonArray();
		String previous = null;
		for (JsonObject record : records) {
			String name = text(record, "username", null).toLowerCase(Locale.ROOT);
			if (name.equals(previous)) continue;
			history.add(record);
			previous = name;
		}
		return history;
	}

	private static void append(ArrayList<JsonObject> records, Set<String> seen, JsonArray source) {
		for (JsonElement element : source) {
			JsonObject record = element.getAsJsonObject();
			String name = text(record, "username", null).toLowerCase(Locale.ROOT);
			String date = text(record, "changed_at", null);
			String day = date.length() >= 10 ? date.substring(0, 10) : "";
			if (seen.add(name + "|" + day)) records.add(record);
		}
	}

	private static JsonArray array(JsonObject object, String key) {
		return object.get(key) instanceof JsonArray values ? values : null;
	}

	private static boolean primitive(JsonObject object, String key) {
		JsonElement value = object.get(key);
		return value != null && value.isJsonPrimitive();
	}

	private static String text(JsonObject object, String key, String alternate) {
		if (primitive(object, key)) return object.get(key).getAsString();
		return alternate != null && primitive(object, alternate) ? object.get(alternate).getAsString() : "";
	}
}
