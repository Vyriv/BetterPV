package dev.vy.betterpv.client.data;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.TextColor;

/** Maxwell's powers, with stone IDs and rarities from the Hypixel item catalog. */
public record AccessoryPower(String name, String nativeIcon, Stone stone, Stats stats) {
	// Base strengths verified against NEU's stone lore at 250 AP. Unique bonuses are fixed.
	// Starter and intermediate coefficients come from the SkyBlock Wiki Powers table.
	private static final Map<String, Stats> STATS = readStats();

	public static final List<AccessoryPower> ALL = List.of(
		basic("Fortuitous", "gold_ingot"),
		basic("Pretty", "oxeye_daisy"),
		basic("Protected", "iron_chestplate"),
		basic("Simple", "stone"),
		basic("Warrior", "diamond"),
		basic("Commando", "stick"),
		basic("Disciplined", "iron_sword"),
		basic("Inspired", "lapis_lazuli"),
		basic("Ominous", "prismarine_crystals"),
		basic("Prepared", "bread"),
		stone("Adept", "END_STONE_SHULKER", "End Stone Shulker", ChatFormatting.BLUE),
		stone("Bizarre", "ECCENTRIC_PAINTING", "Eccentric Painting", ChatFormatting.GOLD),
		stone("Bloody", "BEATING_HEART", "Beating Heart", ChatFormatting.BLUE),
		stone("Bubba", "BUBBA_BLISTER", "Bubba Blister", ChatFormatting.GOLD),
		stone("Buttery", "SUNFLOWER_BUTTER", "Sunflower Butter", ChatFormatting.BLUE),
		stone("Crumbly", "CHOCOLATE_CHIP", "Fang-tastic Chocolate Chip", ChatFormatting.GOLD),
		stone("Demonic", "HORNS_OF_TORMENT", "Horns of Torment", ChatFormatting.DARK_PURPLE),
		stone("Forceful", "ACACIA_BIRDHOUSE", "Acacia Birdhouse", ChatFormatting.BLUE),
		stone("Frozen", "GLACITE_SHARD", "Glacite Chunk", ChatFormatting.GOLD),
		stone("Healthy", "VITAMIN_DEATH", "Vitamin Death", ChatFormatting.GOLD),
		stone("Hurtful", "MAGMA_URCHIN", "Magma Urchin", ChatFormatting.DARK_PURPLE),
		stone("Itchy", "FURBALL", "Furball", ChatFormatting.BLUE),
		stone("Labgrown", "DIAMOND_FLESH", "Diamond Flesh", ChatFormatting.BLUE),
		stone("Mythical", "OBSIDIAN_TABLET", "Obsidian Tablet", ChatFormatting.BLUE),
		stone("Pleasant", "PRECIOUS_PEARL", "Precious Pearl", ChatFormatting.DARK_PURPLE),
		stone("Sanguisuge", "DISPLACED_LEECH", "Displaced Leech", ChatFormatting.GREEN),
		stone("Scorching", "SCORCHED_BOOKS", "Scorched Books", ChatFormatting.LIGHT_PURPLE),
		stone("Shaded", "DARK_ORB", "Dark Orb", ChatFormatting.BLUE),
		stone("Sighted", "ENDER_MONOCLE", "Ender Monocle", ChatFormatting.BLUE),
		stone("Silky", "LUXURIOUS_SPOOL", "Luxurious Spool", ChatFormatting.GREEN),
		stone("Slender", "HAZMAT_ENDERMAN", "Hazmat Enderman", ChatFormatting.GOLD),
		stone("Strong", "MANDRAA", "Mandraa", ChatFormatting.BLUE),
		stone("Sweet", "ROCK_CANDY", "Rock Candy", ChatFormatting.GREEN)
	);

	public record Stats(int combatLevel, Map<String, Double> scaled, Map<String, Double> unique) {}

	private static Map<String, Stats> readStats() {
		var stream = Objects.requireNonNull(AccessoryPower.class.getResourceAsStream("/data/betterpv/accessory_power_stats.json"));
		try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
			java.lang.reflect.Type type = new TypeToken<Map<String, Stats>>() {}.getType();
			return new Gson().fromJson(reader, type);
		} catch (java.io.IOException exception) {
			throw new java.io.UncheckedIOException(exception);
		}
	}

	public record Stone(String id, String name, ChatFormatting rarityColor) {
		public String itemModel() {
			return "hypixel_skyblock:item/power_stones/" + id.toLowerCase(Locale.ROOT);
		}
	}

	private static AccessoryPower basic(String power, String icon) {
		return new AccessoryPower(power, icon, null, STATS.get(power.toLowerCase(Locale.ROOT)));
	}

	private static AccessoryPower stone(String power, String id, String name, ChatFormatting color) {
		return new AccessoryPower(power, null, new Stone(id, name, color), STATS.get(power.toLowerCase(Locale.ROOT)));
	}

	public String id() {
		return name.toLowerCase(Locale.ROOT);
	}

	public int nameColor() {
		if (stone != null) return TextColor.fromLegacyFormat(stone.rarityColor()).getValue();
		return 0x55FF55;
	}

	public int combatLevel() {
		return stats.combatLevel();
	}

	public static double statMultiplier(int magicalPower) {
		return 29.97 * Math.pow(Math.log1p(0.0019 * Math.max(0, magicalPower)), 1.2);
	}

	public boolean unlocked(Set<String> learnedPowers, String selectedPower, int playerCombatLevel) {
		return id().equals(selectedPower) || learnedPowers.contains(id())
			|| (stone == null && playerCombatLevel >= combatLevel());
	}

	public String unlockCost(double stonePrice) {
		if (stone == null) return "Free";
		double total = stonePrice * 9;
		if (total <= 0 || !Double.isFinite(total)) return "N/A";
		String coins = total == Math.rint(total) ? FormatUtil.commas(Math.round(total)) : FormatUtil.twoDecimals(total);
		return coins + " coins";
	}
}
