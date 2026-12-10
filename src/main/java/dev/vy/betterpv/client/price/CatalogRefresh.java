package dev.vy.betterpv.client.price;

import dev.vy.betterpv.BetterPV;
import dev.vy.betterpv.client.api.BetterPvSessionAuth;
import dev.vy.betterpv.client.api.ProtectedGet;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

final class CatalogRefresh<T, S> {
	private static final long FRESH_MILLIS = TimeUnit.HOURS.toMillis(12);
	private static final long MAX_RETRY_MILLIS = TimeUnit.MINUTES.toMillis(5);
	private static final long EMPTY_RECOVERY_MILLIS = TimeUnit.MINUTES.toMillis(15);
	private static final long MIN_RATE_LIMIT_MILLIS = TimeUnit.MINUTES.toMillis(1);

	@FunctionalInterface
	interface Loader<T, S> {
		T load(S scope) throws Exception;
	}

	private final String name;
	private final long retryMillis;
	private final Executor executor;
	private final Supplier<S> currentScope;
	private final Predicate<S> stillCurrent;
	private final Loader<T, S> loader;
	private final LongSupplier clock;
	private final CompletableFuture<Void> ready = new CompletableFuture<>();
	private volatile T snapshot;
	private long refreshedAtNanos;
	private long cooldownDeadlineNanos;
	private S loadingScope;
	private S waitingScope;
	private S authBlockedScope;
	private S authReadyDuringLoad;
	private int failures;

	static <T> CatalogRefresh<T, BetterPvSessionAuth.RequestScope> create(
		String name, long retryMillis, Loader<T, BetterPvSessionAuth.RequestScope> loader
	) {
		var executor = Executors.newSingleThreadExecutor(r -> {
			Thread thread = new Thread(r, "BetterPV-Hypixel" + name);
			thread.setDaemon(true);
			return thread;
		});
		return new CatalogRefresh<>(name, retryMillis, executor, BetterPvSessionAuth::requestScope, BetterPvSessionAuth::isCurrent,
			loader, System::nanoTime);
	}

	CatalogRefresh(String name, long retryMillis, Executor executor, Supplier<S> currentScope,
		Predicate<S> stillCurrent, Loader<T, S> loader, LongSupplier clock) {
		this.name = name;
		this.retryMillis = retryMillis;
		this.executor = executor;
		this.currentScope = currentScope;
		this.stillCurrent = stillCurrent;
		this.loader = loader;
		this.clock = clock;
	}

	T snapshot() { return snapshot; }

	void request() {
		request(currentScope.get());
	}

	synchronized void prefetch(S scope) {
		if (scope == null || !stillCurrent.test(scope)) return;
		if (loadingScope == scope) authReadyDuringLoad = scope;
		if (authBlockedScope == scope) clearAuthCooldown();
		request(scope);
	}

	synchronized void request(S scope) {
		if (scope == null || !stillCurrent.test(scope)) return;
		if (loadingScope != null) {
			if (loadingScope != scope) waitingScope = scope;
			return;
		}
		if (authBlockedScope != null && authBlockedScope != scope) clearAuthCooldown();
		long now = clock.getAsLong();
		if (snapshot != null && now - refreshedAtNanos < TimeUnit.MILLISECONDS.toNanos(FRESH_MILLIS)) return;
		if (cooldownDeadlineNanos != 0L && cooldownDeadlineNanos - now > 0L) return;
		loadingScope = scope;
		executor.execute(() -> refresh(scope));
	}

	private void clearAuthCooldown() {
		authBlockedScope = null;
		cooldownDeadlineNanos = 0L;
		failures = 0;
	}

	void awaitReady(long timeoutMillis) {
		if (snapshot != null) {
			request();
			return;
		}
		request();
		try {
			ready.get(Math.max(0L, timeoutMillis), TimeUnit.MILLISECONDS);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException | TimeoutException ignored) {
			// The caller can continue with its existing fallback.
		}
	}

	CompletableFuture<Void> whenReady(long timeoutMillis) {
		request();
		return ready.copy().completeOnTimeout(null, timeoutMillis, TimeUnit.MILLISECONDS);
	}

	private void refresh(S scope) {
		T result = null;
		long retryAfter = 0L;
		ProtectedGet.Failure.Kind failureKind = ProtectedGet.Failure.Kind.PERSISTENT;
		boolean interrupted = false;
		try {
			if (stillCurrent.test(scope)) result = loader.load(scope);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			interrupted = true;
		} catch (Exception exception) {
			if (exception instanceof ProtectedGet.Failure failure) {
				failureKind = failure.kind();
				retryAfter = failure.retryAfterMillis();
			} else if (exception instanceof IOException) {
				failureKind = ProtectedGet.Failure.Kind.TRANSIENT;
			}
			if (stillCurrent.test(scope)) BetterPV.LOGGER.warn("Failed to refresh Hypixel {}: {}", name, exception.getMessage());
		}
		synchronized (this) {
			loadingScope = null;
			boolean authBecameReady = authReadyDuringLoad == scope;
			authReadyDuringLoad = null;
			S waiting = waitingScope;
			waitingScope = null;
			if (!stillCurrent.test(scope)) {
				if (retryAfter > 0L && failureKind != ProtectedGet.Failure.Kind.AUTHENTICATION_PENDING) rememberCooldown(retryAfter);
				if (waiting != null) request(waiting);
				return;
			}
			if (result != null) {
				snapshot = result;
				refreshedAtNanos = clock.getAsLong();
				clearAuthCooldown();
				ready.complete(null);
			} else if (!interrupted) {
				if (failureKind == ProtectedGet.Failure.Kind.AUTHENTICATION_PENDING && authBecameReady) {
					clearAuthCooldown();
					request(scope);
				} else {
					authBlockedScope = failureKind == ProtectedGet.Failure.Kind.AUTHENTICATION_PENDING ? scope : null;
					rememberCooldown(Math.max(retryAfter, failureDelay(failureKind)));
				}
			}
		}
	}

	private void rememberCooldown(long delayMillis) {
		cooldownDeadlineNanos = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(delayMillis);
	}

	private long failureDelay(ProtectedGet.Failure.Kind kind) {
		int retryBudget = switch (kind) {
			case AUTHENTICATION_PENDING, TRANSIENT -> snapshot == null ? 3 : 2;
			case RATE_LIMITED -> 1;
			case PERSISTENT -> 0;
		};
		if (failures >= retryBudget) {
			failures = 0;
			return snapshot == null ? EMPTY_RECOVERY_MILLIS : FRESH_MILLIS;
		}
		long base = retryMillis << failures++;
		if (kind == ProtectedGet.Failure.Kind.RATE_LIMITED) base = Math.max(base, MIN_RATE_LIMIT_MILLIS);
		return Math.min(MAX_RETRY_MILLIS, ProtectedGet.retryDelayMillis(base, 0L));
	}
}
