package dev.vy.betterpv.client.data;

import com.google.gson.JsonObject;
import java.util.*;

/** Extends reviewed families with current NEU chains and unambiguous accessory-consuming recipes. */
public final class AccessoryFamilyResolver {
    public record Position(String root, int rank) {}
    private AccessoryFamilyResolver() {}

    public static Map<String, Position> resolve(Map<String, Position> seed, Map<String, String> aliases,
        Collection<JsonObject> catalogue, Collection<JsonObject> repository, Map<String, List<String>> upgrades) {
        var graph = new Graph(seed, aliases);
        var accessoryIds = new HashSet<String>(seed.keySet());
        for (var item : catalogue) if (item.has("id") && item.has("category") && "ACCESSORY".equals(item.get("category").getAsString()))
            accessoryIds.add(graph.id(item.get("id").getAsString()));
        var groups = new HashMap<String, List<String>>();
        seed.forEach((id, position) -> groups.computeIfAbsent(position.root(), key -> new ArrayList<>()).add(id));
        for (var group : groups.values()) {
            group.sort(Comparator.comparingInt(id -> seed.get(id).rank()));
            for (int i = 1; i < group.size(); i++) {
                graph.union(group.getFirst(), group.get(i));
                if (seed.get(group.get(i - 1)).rank() < seed.get(group.get(i)).rank()) graph.edge(group.get(i - 1), group.get(i));
            }
        }
        upgrades.forEach((lower, higher) -> {
            for (var target : higher) if (accessoryIds.contains(graph.id(lower)) && accessoryIds.contains(graph.id(target))) graph.edge(lower, target);
        });
        var methods = AccessoryUpgradeMethods.index(repository);
        for (var entry : methods.entrySet()) {
            String target = graph.id(entry.getKey());
            if (!accessoryIds.contains(target)) continue;
            for (var method : entry.getValue()) {
                var inputs = method.inputs().keySet().stream().map(graph::id).filter(accessoryIds::contains).distinct().toList();
                // Multiple accessory ingredients can combine independent effects; do not merge those families.
                if (inputs.size() == 1 && !inputs.getFirst().equals(target)) graph.edge(inputs.getFirst(), target);
            }
        }
        var members = new HashMap<String, List<String>>();
        for (String id : accessoryIds) members.computeIfAbsent(graph.find(id), key -> new ArrayList<>()).add(id);
        var result = new HashMap<>(seed);
        for (var group : members.values()) {
            if (group.size() < 2) continue;
            String root = group.stream().filter(seed::containsKey).map(id -> seed.get(id).root()).sorted().findFirst().orElseGet(() -> group.stream().sorted().findFirst().orElseThrow());
            for (String id : group) result.put(id, new Position(root, graph.rank(id, new HashSet<>())));
        }
        return Map.copyOf(result);
    }

    private static final class Graph {
        private final Map<String, Position> seed;
        private final Map<String, String> aliases, parent = new HashMap<>();
        private final Map<String, Set<String>> lower = new HashMap<>();
        private final Map<String, Integer> ranks = new HashMap<>();
        Graph(Map<String, Position> seed, Map<String, String> aliases) { this.seed = seed; this.aliases = aliases; }
        String id(String id) { String key = id.trim().toUpperCase(Locale.ROOT); return aliases.getOrDefault(key, key); }
        String find(String key) {
            key = id(key); String next = parent.get(key);
            if (next == null || next.equals(key)) return key;
            String root = find(next); parent.put(key, root); return root;
        }
        void union(String a, String b) { String left = find(a), right = find(b); if (!left.equals(right)) parent.put(right, left); }
        void edge(String a, String b) {
            a = id(a); b = id(b); if (a.equals(b)) return;
            Position left = seed.get(a), right = seed.get(b);
            if (left != null && right != null) {
                if (!left.root().equals(right.root())) return;
                // Explicit family ordering corrects NEU chains that are historically reversed.
                if (left.rank() >= right.rank()) return;
            }
            union(a, b); lower.computeIfAbsent(b, key -> new HashSet<>()).add(a);
        }
        int rank(String id, Set<String> visiting) {
            if (ranks.containsKey(id)) return ranks.get(id);
            int value = seed.containsKey(id) ? seed.get(id).rank() : 0;
            if (!visiting.add(id)) return value;
            for (String predecessor : lower.getOrDefault(id, Set.of())) value = Math.max(value, rank(predecessor, visiting) + 1);
            visiting.remove(id); ranks.put(id, value); return value;
        }
    }
}
