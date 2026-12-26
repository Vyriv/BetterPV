package dev.vy.betterpv.client.data;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;

/** Canonical essence quantities for the shop panels and profile valuation. */
public final class EssenceBalances {
	private EssenceBalances() {}

	/** Legacy zero default for callers of currencies whose missing value means zero. */
	public static int balance(JsonObject member, String type) {
		return lookup(member, type).orElse(0);
	}

	/** Missing or invalid currency data is distinct from an explicit zero. */
	public static OptionalInt lookup(JsonObject member, String type) {
		Integer amount = read(member).get(type);
		return amount == null ? OptionalInt.empty() : OptionalInt.of(amount);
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
		return balances;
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
