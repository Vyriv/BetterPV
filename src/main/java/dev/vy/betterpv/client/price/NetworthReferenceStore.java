package dev.vy.betterpv.client.price;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import dev.vy.betterpv.BetterPV;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local evidence only. Base and whole-item references must never share a key. */
final class NetworthReferenceStore {
    private static final Map<String, NetworthPrices.Reference> REFERENCES = new ConcurrentHashMap<>();
    private static final AtomicBoolean STARTED = new AtomicBoolean(), DIRTY = new AtomicBoolean();
    private static final java.util.concurrent.ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "BetterPV-NetworthReferences"); thread.setDaemon(true); return thread;
    });
    private static final Path FILE = Path.of(System.getProperty("betterpv.networthReferences", Path.of(System.getProperty("user.home"), ".betterpv", "networth-references.json").toString()));
    static void start() {
        if (!STARTED.compareAndSet(false, true)) return;
        IO.execute(() -> {
            try {
                if (Files.isRegularFile(FILE)) {
                    var root = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
                    for (var entry : root.entrySet()) {
                        var ref = new Gson().fromJson(entry.getValue(), NetworthPrices.Reference.class);
                        if (ref != null && !entry.getValue().getAsJsonObject().has("complete"))
                            ref = new NetworthPrices.Reference(ref.value(), ref.basis(), ref.estimated(), true);
                        if (ref != null && Double.isFinite(ref.value()) && ref.value() >= 0) REFERENCES.putIfAbsent(entry.getKey(), ref);
                    }
                    ItemPricer.pricesPublished();
                }
            } catch (Exception e) { BetterPV.LOGGER.warn("Could not read networth references", e); }
        });
    }
    static NetworthPrices.Reference get(String key) { start(); return REFERENCES.get(key); }
    static void put(String key, NetworthPrices.Reference ref) {
        start();
        if (ref.equals(REFERENCES.put(key, ref)) || !DIRTY.compareAndSet(false, true)) return;
        IO.schedule(() -> {
            DIRTY.set(false);
            try {
                Files.createDirectories(FILE.getParent());
                Path temp = Files.createTempFile(FILE.getParent(), "networth-references-", ".tmp");
                Files.writeString(temp, new Gson().toJson(REFERENCES));
                try { Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING); }
            } catch (Exception e) { BetterPV.LOGGER.warn("Could not save networth references", e); }
        }, 2, TimeUnit.SECONDS);
    }
}
