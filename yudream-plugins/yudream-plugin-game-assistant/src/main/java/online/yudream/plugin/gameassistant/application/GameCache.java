package online.yudream.plugin.gameassistant.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.Function;

/** Only complete successful query results are cached; original fetch timestamps are retained. */
public final class GameCache {
    private record Cached(GameResult result, long expiresAt) {}
    private final Map<String, Cached> values = new LinkedHashMap<>();
    private final Clock clock;
    public GameCache(Clock clock) { this.clock = clock; }
    public GameResult get(String key, Duration ttl, Supplier<GameResult> fetch) {
        return get(key, ttl, fetch, ignored -> Instant.MAX);
    }
    public GameResult get(String key, Duration ttl, Supplier<GameResult> fetch, Function<GameResult, Instant> validUntil) {
        synchronized (values) {
            Cached value = values.get(key);
            if (value != null && value.expiresAt > clock.millis()) return value.result;
            values.remove(key);
        }
        GameResult result = fetch.get();
        synchronized (values) {
            Instant expiry = clock.instant().plus(ttl);
            Instant boundary = validUntil.apply(result);
            values.put(key, new Cached(result, boundary.isBefore(expiry) ? boundary.toEpochMilli() : expiry.toEpochMilli()));
            while (values.size() > 256) values.remove(values.keySet().iterator().next());
        }
        return result;
    }
}
