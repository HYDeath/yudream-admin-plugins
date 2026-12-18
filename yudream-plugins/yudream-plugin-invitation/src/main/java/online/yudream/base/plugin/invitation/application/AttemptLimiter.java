package online.yudream.base.plugin.invitation.application;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 固定窗口限流：每个键每分钟 {@code limit} 次。只存在内存里，重启后清零。 */
final class AttemptLimiter {
    private static final long WINDOW = 60_000L;
    private static final int MAX_KEYS = 10_000;
    private final int limit;
    private final Map<String, long[]> windows = new ConcurrentHashMap<>();

    AttemptLimiter(int limit) {
        this.limit = limit;
    }

    boolean allow(String key) {
        long now = System.currentTimeMillis();
        if (windows.size() > MAX_KEYS) windows.values().removeIf(window -> now - window[0] >= WINDOW);
        return windows.compute(key, (ignored, current) -> current == null || now - current[0] >= WINDOW
                ? new long[]{now, 1} : new long[]{current[0], current[1] + 1})[1] <= limit;
    }
}
