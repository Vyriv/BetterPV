package dev.vy.betterpv.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vy.betterpv.client.api.BetterPVConfig;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.components.ChatComponent;

final class BetterPvAnnouncements {
	private static final String FALLBACK_PATH = "/v1/updates/betterpv/announcements";
	private static final int MAX_ANNOUNCEMENTS = 20;
	private static volatile boolean polling;
	private static volatile long nextPollAt;
	private static String installedVersion;
	private static String etag;
	private static int failures;
	private static final Pattern NON_TEXT = Pattern.compile("[§\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");
	private static final AtomicReference<Delivery> READY = new AtomicReference<>();

	private BetterPvAnnouncements() {}

	static void initialize(CompletableFuture<JsonObject> updates, String installedVersion) {
		BetterPvAnnouncements.installedVersion = installedVersion;
		int jitter = ThreadLocalRandom.current().nextInt(0, 11);
		nextPollAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(updates == null ? jitter : 55 + jitter);
		if (updates != null) useStartupFeed(updates, installedVersion, BetterPvAnnouncements::prepareDelivery, () -> {});
	}

	static void useStartupFeed(CompletableFuture<JsonObject> updates, String installedVersion,
			Consumer<List<Announcement>> accept, Runnable fallback) {
		updates.thenAccept(root -> {
			String latest = root != null && root.get("betterpv") instanceof JsonObject release ? string(release, "version") : null;
			List<Announcement> results = read(root, "betterpvAnnouncements", installedVersion, latest, System.currentTimeMillis());
			if (results == null) fallback.run();
			else accept.accept(results);
		});
	}

	private static void poll() {
		polling = true;
		VyaddonsUpdateChecker.fetchMetadataResponse(FALLBACK_PATH, etag).handleAsync((response, failure) -> {
			try {
				if (failure == null && acceptPoll(response)) failures = 0;
				else failures = Math.min(4, failures + 1);
			} finally {
				int jitter = ThreadLocalRandom.current().nextInt(-10, 11);
				nextPollAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(pollDelaySeconds(failures, jitter));
				polling = false;
			}
			return null;
		});
	}

	private static boolean acceptPoll(HttpResponse<String> response) {
		if (response == null) return false;
		if (response.statusCode() == 304 && etag != null) {
			Delivery previous = READY.get();
			if (previous != null) READY.compareAndSet(previous, new Delivery(previous.items(), System.nanoTime()));
			return true;
		}
		JsonObject root = VyaddonsUpdateChecker.parseMetadata(response);
		List<Announcement> results = read(root, "announcements", installedVersion,
			root == null ? null : string(root, "latestVersion"), System.currentTimeMillis());
		if (results == null) return false;
		etag = response.headers().firstValue("ETag").filter(value -> value.length() <= 128).orElse(null);
		prepareDelivery(results);
		return true;
	}

	static int pollDelaySeconds(int failures, int jitter) {
		return Math.min(900, (60 << failures) + jitter);
	}

	private static void prepareDelivery(List<Announcement> results) {
		READY.set(results.isEmpty() ? null : new Delivery(results, System.nanoTime()));
	}

	static void display(Minecraft client) {
		if (installedVersion == null || client.player == null || client.level == null || client.gui == null) return;
		long nowNanos = System.nanoTime();
		Delivery delivery = READY.get();
		if (!polling && nowNanos - nextPollAt >= 0) poll();
		if (delivery == null || nowNanos - delivery.fetchedAt() >= TimeUnit.SECONDS.toNanos(45)) return;
		if (!READY.compareAndSet(delivery, null)) return;
		long now = System.currentTimeMillis();
		boolean changed = false;
		for (Announcement item : delivery.items()) {
			if (item.expiresAt() <= now || !BetterPVConfig.markAnnouncementSeen(item.id())) continue;
			int width = Math.min(ChatComponent.getWidth(client.options.chatWidth().get()),
				client.getWindow().getGuiScaledWidth() - 8);
			double scale = Math.max(0.1, client.options.chatScale().get());
			int unscaledWidth = (int) Math.floor(width / scale);
			int dashes = Math.max(1, unscaledWidth / Math.max(1, client.font.width("-")));
			client.gui.hud.getChat().addClientSystemMessage(chatLine(item.message(), dashes));
			changed = true;
		}
		if (changed) CompletableFuture.runAsync(BetterPVConfig::flushAnnouncementHistory);
	}

	static Component chatLine(String message, int dashes) {
		String separator = "-".repeat(dashes);
		return Component.empty()
			.append(Component.literal(separator + "\n").withColor(0xC9A7FF))
			.append(Component.literal("[BetterPV] ").withColor(0xC9A7FF))
			.append(Component.literal(message).withColor(0xFFFFFF))
			.append(Component.literal("\n" + separator).withColor(0xC9A7FF));
	}

	static List<Announcement> read(JsonObject root, String field, String installed, String latest, long now) {
		if (root == null || !(root.get(field) instanceof JsonArray array) || array.size() > MAX_ANNOUNCEMENTS) return null;
		List<Announcement> items = new ArrayList<>();
		for (JsonElement entry : array) {
			if (!(entry instanceof JsonObject item)) continue;
			try {
				String id = string(item, "id");
				String message = string(item, "message");
				if (id == null || message == null || message.isBlank() || message.length() > 500
					|| message.codePointCount(0, message.length()) > 250 || NON_TEXT.matcher(message).find()) continue;
				UUID uuid = UUID.fromString(id);
				if (!uuid.toString().equals(id) || uuid.version() != 4) continue;
				if (!item.has("expiresAt") || !item.get("expiresAt").isJsonPrimitive()
					|| !item.getAsJsonPrimitive("expiresAt").isNumber()) continue;
				long expiry = Long.parseLong(item.get("expiresAt").getAsString());
				String audience = string(item, "targeting");
				if (expiry > now && audience != null && matches(item, audience, installed, latest)) {
					items.add(new Announcement(uuid, message, expiry));
				}
			} catch (IllegalArgumentException ignored) {
			}
		}
		return List.copyOf(items);
	}

	private static boolean matches(JsonObject item, String audience, String installed, String latest) {
		return switch (audience) {
			case "all" -> true;
			case "specific" -> matchesSpecific(item.get("versions"), installed);
			case "outdated" -> {
				Integer comparison = VyaddonsUpdateChecker.compareVersions(installed, latest);
				yield comparison != null && comparison < 0;
			}
			default -> false;
		};
	}

	private static boolean matchesSpecific(JsonElement value, String installed) {
		if (!(value instanceof JsonArray versions) || versions.size() > 12) return false;
		String normalized = VyaddonsUpdateChecker.normalizeVersion(installed);
		String base = VyaddonsUpdateChecker.displayVersion(installed);
		for (JsonElement version : versions) {
			if (!version.isJsonPrimitive() || !version.getAsJsonPrimitive().isString()) continue;
			String target = version.getAsString();
			if (target.equalsIgnoreCase(target.indexOf('+') >= 0 ? normalized : base)) return true;
		}
		return false;
	}

	private static String string(JsonObject object, String key) {
		JsonElement value = object.get(key);
		return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
	}

	record Announcement(UUID id, String message, long expiresAt) {}

	private record Delivery(List<Announcement> items, long fetchedAt) {}
}
