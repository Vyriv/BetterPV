package dev.vy.betterpv.client.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Canonical essence quantities for the shop panels and profile valuation. */
public final class EssenceBalances {
	private EssenceBalances() {}

	public static int balance(JsonObject member, String type) {
		JsonObject currencies = member == null ? null : Leveling.obj(member.get("currencies"));
		JsonObject raw = currencies == null ? null : Leveling.obj(currencies.get("essence"));
		if (raw != null) {
			Integer exact = amount(raw.get(type));
			if (exact != null) return exact;
			for (var entry : raw.entrySet()) {
				if (!type.equals(type(entry.getKey()))) continue;
				Integer alias = amount(entry.getValue());
				if (alias != null) return alias;
			}
		}
		Integer legacy = "FOSSIL".equals(type) ? fossilDust(member) : null;
		return legacy == null ? 0 : legacy;
	}

	public static Map<String, Integer> read(JsonObject member) {
		Map<String, Integer> balances = new LinkedHashMap<>();
		JsonObject currencies = member == null ? null : Leveling.obj(member.get("currencies"));
		JsonObject raw = currencies == null ? null : Leveling.obj(currencies.get("essence"));
		if (raw != null) {
			// Exact profile currency keys take precedence over aliases, even when the balance is zero.
			for (var entry : raw.entrySet()) {
				String type = type(entry.getKey());
				Integer amount = amount(entry.getValue());
				if (amount != null && type.equals(entry.getKey())) balances.put(type, amount);
			}
			for (var entry : raw.entrySet()) {
				Integer amount = amount(entry.getValue());
				if (amount != null) balances.putIfAbsent(type(entry.getKey()), amount);
			}
		}
		Integer dust = fossilDust(member);
		if (dust != null) balances.putIfAbsent("FOSSIL", dust);
		return balances;
	}

	private static Integer fossilDust(JsonObject member) {
		JsonObject glacite = member == null ? null : Leveling.obj(member.get("glacite_player_data"));
		return glacite == null ? null : amount(glacite.get("fossil_dust"));
	}

	private static String type(String key) {
		String id = key.toUpperCase(Locale.ROOT);
		if (id.equals("FOSSIL_DUST")) return "FOSSIL";
		if (id.startsWith("ESSENCE_")) return id.substring(8);
		if (id.endsWith("_ESSENCE")) return id.substring(0, id.length() - 8);
		return id;
	}

	private static Integer amount(JsonElement field) {
		if (field instanceof JsonObject object) field = object.get("current");
		Double amount = Leveling.numDouble(field);
		return amount == null || !Double.isFinite(amount) || amount < 0
			? null : (int) Math.min(Integer.MAX_VALUE, amount);
	}
}
