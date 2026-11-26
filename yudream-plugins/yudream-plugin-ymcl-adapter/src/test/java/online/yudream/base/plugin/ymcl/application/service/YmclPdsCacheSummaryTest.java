package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclPdsAdminController;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsCacheSummaryTest {
    @Test
    void aggregatesAllPagesForCurrentTargetWithoutCountingOtherTargetsOrReferenceBytesTwice() {
        var docs = new Documents();
        for (int i = 0; i < 205; i++) docs.save("ymcl_pds_objects", "ready-" + i,
                Map.of("target", "target-a", "status", "ready", "size", 7));
        docs.save("ymcl_pds_objects", "other", Map.of("target", "target-b", "status", "ready", "size", 9999));
        docs.save("ymcl_pds_objects", "waiting", Map.of("target", "target-a", "status", "pending", "queueKey", "target-a:pending", "expectedSize", 900));
        docs.save("ymcl_pds_objects", "retry", Map.of("target", "target-a", "status", "failed", "queueKey", "target-a:failed"));
        docs.save("ymcl_pds_objects", "exhausted", Map.of("target", "target-a", "status", "failed", "queueKey", "target-a:exhausted"));
        var objects = YmclPdsCacheSummary.read(docs, "ymcl_pds_objects", "target-a");
        assertEquals(208L, objects.get("total"));
        assertEquals(1435L, objects.get("readyBytes"));
        assertEquals(2L, objects.get("queued"));
        assertEquals(1L, objects.get("retrying"));
        assertEquals(1L, objects.get("stopped"));
        assertEquals(205L, ((Map<?, ?>) objects.get("counts")).get("ready"));
        docs.save("ymcl_pds_resources", "working", Map.of("target", "target-a", "status", "resolving", "queueKey", "target-a:work"));
        docs.save("ymcl_pds_resources", "blocked", Map.of("target", "target-a", "status", "blocked", "queueKey", "target-a:done"));
        var resources = YmclPdsCacheSummary.read(docs, "ymcl_pds_resources", "target-a");
        assertEquals(1L, resources.get("queued"));
        assertEquals(1L, resources.get("active"));
        assertEquals(1L, resources.get("stopped"));
        assertEquals(0L, resources.get("readyBytes"));
    }

    @Test
    void objectSearchAppliesBeforePaginationAndSummaryRequiresPublishPermission() throws Exception {
        var docs = new Documents();
        for (String prefix : new String[]{"a", "b", "c"}) {
            String sha = prefix.repeat(128);
            docs.save("ymcl_pds_objects", sha, Map.of("target", "target-a", "status", "ready", "stateKey", "target-a:ready", "sha512", sha));
        }
        try (var mirrors = new YmclPdsMirrorService(docs, new FileStore(), null, null, "target-a", 1024, "")) {
            var result = mirrors.objectPage(1, 1, "ready", "BBB");
            assertEquals(1L, result.get("total"));
            assertEquals("b".repeat(128), YmclPdsMirrorService.maps(result.get("items")).getFirst().get("sha512"));
        }
        var annotation = YmclPdsAdminController.class.getMethod("summary", PluginHttpRequest.class).getAnnotation(PluginHttpEndpoint.class);
        assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION, annotation.permission());
        assertEquals("GET", annotation.method());
    }
}
