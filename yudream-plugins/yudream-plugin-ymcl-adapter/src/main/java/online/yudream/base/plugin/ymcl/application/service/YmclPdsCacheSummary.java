package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 当前目标的全量聚合；分页查询存储，不把所有缓存元数据传给浏览器。 */
final class YmclPdsCacheSummary {
    private YmclPdsCacheSummary() {}

    static Map<String, Object> read(PluginDocumentStore documents, String collection, String target) {
        var counts = new LinkedHashMap<String, Long>();
        for (String status : List.of("pending", "resolving", "syncing", "ready", "failed", "blocked")) counts.put(status, 0L);
        long total = 0, bytes = 0, queued = 0, retrying = 0;
        for (int page = 1; ; page++) {
            var rows = documents.findByField(collection, "target", target, page, 200);
            for (var row : rows) {
                String status = String.valueOf(row.get("status"));
                counts.computeIfPresent(status, (key, value) -> value + 1);
                total++;
                if ("ready".equals(status)) bytes += number(row.get("size"));
                String queue = String.valueOf(row.get("queueKey"));
                boolean work = queue.equals(target + ":work") || queue.equals(target + ":pending")
                        || queue.equals(target + ":syncing") || queue.equals(target + ":failed");
                if (work) queued++;
                if (work && "failed".equals(status)) retrying++;
            }
            if (rows.size() < 200) break;
        }
        return Map.of("total", total, "counts", counts, "readyBytes", bytes,
                "queued", queued, "active", counts.get("resolving") + counts.get("syncing"),
                "retrying", retrying, "stopped", counts.get("failed") - retrying + counts.get("blocked"));
    }

    private static long number(Object value) {
        try { return Math.max(0, Long.parseLong(String.valueOf(value))); }
        catch (NumberFormatException e) { return 0; }
    }
}
