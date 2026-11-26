package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 按托管目标累计有效 GET 跳转/回源请求；不估算 PDS 实际传输字节。 */
public final class YmclPdsRequestStats implements AutoCloseable {
    private static final String COLLECTION = "ymcl_pds_requests";
    private final PluginDocumentStore documents;
    private final Map<String, Counter> counters = new LinkedHashMap<>();
    private ScheduledExecutorService worker;

    private static final class Counter {
        long hits;
        long fallbacks;
        String since;
        boolean dirty;
    }

    public YmclPdsRequestStats(PluginDocumentStore documents) { this.documents = documents; }

    public synchronized void start() {
        if (worker != null) return;
        worker = Executors.newSingleThreadScheduledExecutor(r -> {
            var thread = new Thread(r, "ymcl-pds-request-stats");
            thread.setDaemon(true);
            return thread;
        });
        worker.scheduleWithFixedDelay(this::flush, 10, 10, TimeUnit.SECONDS);
    }

    public synchronized void record(String target, boolean hit) {
        try {
            var counter = counter(target);
            if (hit) counter.hits++; else counter.fallbacks++;
            counter.dirty = true;
        } catch (RuntimeException ignored) { /* 统计存储不可用不阻断文件下载。 */ }
    }

    public synchronized Map<String, Object> summary(String target) {
        var counter = counter(target);
        return Map.of("requests", counter.hits + counter.fallbacks, "hits", counter.hits,
                "fallbacks", counter.fallbacks, "since", counter.since);
    }

    private Counter counter(String target) {
        return counters.computeIfAbsent(target, key -> {
            var stored = documents.findById(COLLECTION, key).orElse(Map.of());
            var counter = new Counter();
            counter.hits = number(stored.get("hits"));
            counter.fallbacks = number(stored.get("fallbacks"));
            counter.since = String.valueOf(stored.getOrDefault("since", String.valueOf(System.currentTimeMillis())));
            return counter;
        });
    }

    public synchronized void flush() {
        for (var entry : counters.entrySet()) {
            var counter = entry.getValue();
            if (!counter.dirty) continue;
            try {
                documents.save(COLLECTION, entry.getKey(), Map.of("hits", counter.hits,
                        "fallbacks", counter.fallbacks, "since", counter.since));
                counter.dirty = false;
            } catch (RuntimeException ignored) { /* 保留脏计数，下一轮继续保存。 */ }
        }
    }

    private static long number(Object value) {
        try { return Math.max(0, Long.parseLong(String.valueOf(value))); }
        catch (NumberFormatException e) { return 0; }
    }

    @Override public synchronized void close() {
        if (worker != null) worker.shutdownNow();
        flush();
    }
}
