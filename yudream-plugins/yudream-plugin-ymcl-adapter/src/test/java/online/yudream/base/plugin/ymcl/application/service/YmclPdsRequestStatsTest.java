package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.ymcl.interfaces.support.YmclObjectDownloads;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsRequestStatsTest {
    @Test
    void concurrentRequestsPersistAcrossReloadAndAreIsolatedByTarget() throws Exception {
        var docs = new Documents();
        try (var stats = new YmclPdsRequestStats(docs); var pool = Executors.newFixedThreadPool(8)) {
            var jobs = new java.util.ArrayList<java.util.concurrent.Callable<Void>>();
            for (int i = 0; i < 800; i++) { boolean hit = i % 2 == 0; jobs.add(() -> { stats.record("a", hit); return null; }); }
            for (var future : pool.invokeAll(jobs)) future.get();
            stats.record("b", true);
            assertEquals(800L, stats.summary("a").get("requests"));
            assertEquals(400L, stats.summary("a").get("hits"));
            assertEquals(400L, stats.summary("a").get("fallbacks"));
            assertEquals(1L, stats.summary("b").get("requests"));
        }
        try (var restored = new YmclPdsRequestStats(docs)) {
            assertEquals(800L, restored.summary("a").get("requests"));
            assertEquals(1L, restored.summary("b").get("requests"));
            assertEquals(0L, restored.summary("c").get("requests"));
        }
    }

    @Test
    void failedFlushRetainsCountersAndDoesNotBreakDownloadAccounting() {
        var docs = new Documents();
        var fail = new AtomicBoolean(true);
        var unreliable = (PluginDocumentStore) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{PluginDocumentStore.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("save") && fail.get()) throw new IllegalStateException("offline");
                    return method.invoke(docs, args);
                });
        try (var stats = new YmclPdsRequestStats(unreliable)) {
            stats.record("a", true);
            assertDoesNotThrow(stats::flush);
            assertEquals(1L, stats.summary("a").get("hits"));
            fail.set(false);
            stats.flush();
        }
        try (var restored = new YmclPdsRequestStats(docs)) { assertEquals(1L, restored.summary("a").get("hits")); }
    }

    @Test
    void countsObjectHitsAndLocalFallbackButNotHeadInvalidRangeOrMissingObjects() {
        var docs = new Documents();
        var files = new FileStore();
        byte[] bytes = "content".getBytes();
        String sha = hash(bytes, "SHA-512");
        docs.save("ymcl_pds_objects", "a:" + sha, Map.of("target", "a", "sha512", sha, "status", "ready", "size", bytes.length, "fileId", "cached"));
        files.data.put("cas/" + sha, bytes);
        try (var stats = new YmclPdsRequestStats(docs);
             var mirrors = new YmclPdsMirrorService(docs, files, new Remote(), null, "a", 1024, "", stats)) {
            var controller = new YmclObjectDownloads(files, mirrors);
            var get = request("GET", Map.of());
            assertEquals(200, controller.respond(request("HEAD", Map.of()), sha, true).status());
            assertEquals(0L, stats.summary("a").get("requests"));
            assertEquals(302, controller.respond(get, sha, false).status());
            assertEquals(1L, stats.summary("a").get("hits"));
            docs.delete("ymcl_pds_objects", "a:" + sha);
            assertEquals(206, controller.respond(request("GET", Map.of("Range", List.of("bytes=0-0"))), sha, false).status());
            assertEquals(1L, stats.summary("a").get("fallbacks"));
            assertEquals(416, controller.respond(request("GET", Map.of("Range", List.of("bytes=99-100"))), sha, false).status());
            assertEquals(404, controller.respond(get, "b".repeat(128), false).status());
            assertEquals(2L, stats.summary("a").get("requests"));
        }
    }

    private PluginHttpRequest request(String method, Map<String, List<String>> headers) {
        return new PluginHttpRequest(method, "/mip/objects/file", headers, Map.of(), "", Map.of(), null);
    }
}
