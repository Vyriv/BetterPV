package dev.vy.betterpv.client.price;

import dev.vy.betterpv.client.neu.NeuRepoCache;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** NEU book NBT supplies identities; its source lore distinguishes table enchants and applied upgrade items. */
public final class EnchantmentEconomics {
    public record Upgrade(String item, int tier) {}
    public record Plan(int baseLevel, List<Upgrade> upgrades) {}
    private record Book(boolean table, List<Upgrade> upgrades) {}
    private static volatile Map<String, Book> books = Map.of();
    private static final Pattern ID = Pattern.compile("enchantments:\\{([A-Za-z_]+):(\\d+)");
    private static final Pattern RANGE = Pattern.compile("\\(([IVX]+)(?:[-\\u2013]([IVX]+))?\\)");
    private EnchantmentEconomics() {}

    public static void refresh() {
        Map<String, Book> next = new HashMap<>();
        for (var item : NeuRepoCache.items()) {
            if (!item.has("nbttag") || !item.has("lore")) continue;
            if (!item.has("displayname") || !item.get("displayname").getAsString().contains("Enchanted Book")) continue;
            var id = ID.matcher(item.get("nbttag").getAsString());
            if (!id.find()) continue;
            int level = Integer.parseInt(id.group(2));
            String name = id.group(1).toUpperCase(java.util.Locale.ROOT);
            boolean table = false;
            List<Upgrade> upgrades = new ArrayList<>();
            boolean sources = false;
            for (var line : item.getAsJsonArray("lore")) {
                String text = line.getAsString().replaceAll("\u00a7.", "").trim();
                if (text.equals("Source:") || text.equals("Sources:")) { sources = true; continue; }
                if (!sources) continue;
                if (text.isBlank()) { sources = false; continue; }
                var range = RANGE.matcher(text);
                if (!range.find()) continue;
                int minimum = roman(range.group(1)), maximum = range.group(2) == null ? minimum : roman(range.group(2));
                String source = text.substring(0, range.start()).replaceFirst("^-\\s*", "").trim();
                if (source.equals("Enchantment Table") && minimum <= level && level <= maximum) table = true;
                String ingredient = NeuRepoCache.idForDisplayName(source);
                // Silex quantity depends on the tool's starting level and is already handled by ItemWorth.
                if (ingredient != null && !"SIL_EX".equals(ingredient) && !ingredient.contains(";") && minimum > 1 && minimum <= level)
                    upgrades.add(new Upgrade(ingredient, minimum));
            }
            next.put("ENCHANTMENT_" + name + "_" + level, new Book(table, List.copyOf(upgrades)));
        }
        books = Map.copyOf(next);
    }

    public static boolean tableAcquisition(String key) {
        var alias = EconomicClassifier.enchantment(key);
        String reference = alias.has("reference") ? alias.get("reference").getAsString() : key;
        var book = books.get(reference); return book != null && book.table();
    }
    public static Plan plan(String name, int level) {
        var book = books.get("ENCHANTMENT_" + name + "_" + level);
        if (book == null || book.upgrades().isEmpty()) return null;
        int base = book.upgrades().stream().mapToInt(Upgrade::tier).min().orElse(level + 1) - 1;
        return new Plan(base, book.upgrades());
    }
    private static int roman(String value) {
        int total = 0, previous = 0;
        for (int i = value.length() - 1; i >= 0; i--) { int n = value.charAt(i) == 'X' ? 10 : value.charAt(i) == 'V' ? 5 : 1; total += n < previous ? -n : n; previous = n; }
        return total;
    }
}
