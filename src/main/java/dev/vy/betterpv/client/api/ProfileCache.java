package dev.vy.betterpv.client.api;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Bounded profile cache. Aliases and enrichment inherit the source profile's age. */
final class ProfileCache<V> {
	private final LinkedHashMap<String, Entry<V>> entries = new LinkedHashMap<>();
	private final long lifetimeNanos;
	private final int capacity;
	private final LongSupplier clock;

	ProfileCache(Duration lifetime, int capacity, LongSupplier clock) {
		this.lifetimeNanos = lifetime.toNanos();
		this.capacity = capacity;
		this.clock = clock;
	}

	synchronized V get(String key) {
		long now = clock.getAsLong();
		pruneExpired(now);
		Entry<V> entry = entries.get(key);
		if (entry != null && now - entry.expiresAt() >= 0L) {
			entries.remove(key);
			return null;
		}
		return entry == null ? null : entry.value();
	}

	synchronized void put(String key, V value) {
		long now = clock.getAsLong();
		pruneExpired(now);
		// Reinsertion keeps the earliest expiration at the head even when enrichment replaces a key.
		entries.remove(key);
		if (entries.size() == capacity) entries.pollFirstEntry();
		entries.put(key, new Entry<>(value, now + lifetimeNanos, false));
	}

	synchronized void clear() { entries.clear(); }

	synchronized void putFrom(String source, String key, V value, Predicate<V> matches) {
		V previous = get(source);
		if (previous == null || !matches.test(previous)) return;
		long expiresAt = entries.get(source).expiresAt();
		entries.remove(key);
		if (entries.size() == capacity) entries.pollFirstEntry();
		entries.put(key, new Entry<>(value, expiresAt, false));
	}

	synchronized void update(String key, V value, Predicate<V> matches) {
		V previous = get(key);
		if (previous != null && matches.test(previous)) {
			entries.put(key, new Entry<>(value, entries.get(key).expiresAt(), false));
		}
	}

	synchronized boolean complete(String key, V value) {
		return value != null && get(key) == value && entries.get(key).complete();
	}

	synchronized void markComplete(String key, V value) {
		if (value != null && get(key) == value) {
			entries.put(key, new Entry<>(value, entries.get(key).expiresAt(), true));
		}
	}

	synchronized void markIncomplete(String key) {
		Entry<V> previous = entries.get(key);
		if (previous != null && previous.complete()) {
			entries.put(key, new Entry<>(previous.value(), previous.expiresAt(), false));
		}
	}

	private void pruneExpired(long now) {
		var iterator = entries.values().iterator();
		while (iterator.hasNext() && now - iterator.next().expiresAt() >= 0L) iterator.remove();
	}

	private record Entry<V>(V value, long expiresAt, boolean complete) {}
}
