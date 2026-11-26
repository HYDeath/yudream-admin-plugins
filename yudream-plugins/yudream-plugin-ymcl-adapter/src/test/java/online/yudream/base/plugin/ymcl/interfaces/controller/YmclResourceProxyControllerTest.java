package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.application.service.*;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.domain.resource.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclResourceProxyControllerTest {
    PluginHttpRequest request(String method, String path, Map<String, List<String>> query) {
        return new PluginHttpRequest(method, path, Map.of("Range", List.of("bytes=0-0")), query, "", Map.of(), null);
    }

    @Test
    void tokenGateColdFallbackAndWarmGetAndHeadAreCompatibleWithLauncher() throws Exception {
        var docs = new Documents();
        var remote = new Remote();
        byte[] bytes = "launcher-resource".getBytes();
        String sha = hash(bytes, "SHA-512");
        try (var stats = new YmclPdsRequestStats(docs);
             var mirrors = new YmclPdsMirrorService(docs, new FileStore(), remote,
                (hash, size, sources, file) -> Files.write(file, bytes), "drive", 1024, "", stats);
             var service = new YmclResourceProxyService(docs, mirrors,
                     resource -> new YmclResourceMetadata("modrinth", resource.projectId(), resource.versionId(), resource.filename(),
                             "Demo", "mod", List.of(), List.of(), List.of(), sha, hash(bytes, "SHA-1"), bytes.length, List.of(resource.sourceUrl())),
                     (hash, size, sources, file) -> Files.write(file, bytes), "drive", 1024, 10)) {
            var tokens = new YmclDownloadTokenService(new YmclDownloadSourceService(docs));
            var controller = new YmclResourceProxyController(service, tokens, "token");
            String path = "/v1/proxy/data/AABBCCDD/versions/IIJJKKLL/test.jar";
            assertEquals(401, controller.modrinth(request("GET", path, Map.of())).status());
            assertEquals(0, docs.count("ymcl_pds_resources"));
            var key = String.valueOf(tokens.issue(42L).get("token"));
            var query = Map.of("key", List.of(key), "anything", List.of("do-not-forward"));
            var cold = controller.modrinth(request("GET", path, query));
            assertEquals(302, cold.status());
            assertEquals("https://cdn.modrinth.com/data/AABBCCDD/versions/IIJJKKLL/test.jar", cold.headers().get("Location"));
            assertEquals("pending", cold.headers().get("X-YMCL-Cache"));
            assertEquals("no-store", cold.headers().get("Cache-Control"));
            service.processPending();
            var warm = controller.modrinth(request("GET", path, query));
            assertEquals(302, warm.status());
            assertTrue(warm.headers().get("Location").startsWith("https://test.data.aliyunfile.com/"));
            assertFalse(warm.headers().get("Location").contains(key));
            int links = remote.linkCalls;
            var head = controller.modrinthHead(request("HEAD", path, query));
            assertEquals(200, head.status());
            assertEquals(String.valueOf(bytes.length), head.headers().get("Content-Length"));
            assertFalse(head.headers().containsKey("Location"));
            assertEquals(links, remote.linkCalls);
            assertEquals(400, controller.modrinth(request("GET", "/v1/proxy/data/A/versions/B/%2Ffile.jar", query)).status());
            assertEquals(2L, stats.summary("drive").get("requests"));
            assertEquals(1L, stats.summary("drive").get("hits"));
            assertEquals(1L, stats.summary("drive").get("fallbacks"));
        }
    }

    @Test
    void adminResourceEndpointsRequirePublishAndPublicDownloadsAreUnwrapped() throws Exception {
        for (String name : List.of("resources", "retryResource")) {
            assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION,
                    YmclPdsAdminController.class.getMethod(name, PluginHttpRequest.class).getAnnotation(PluginHttpEndpoint.class).permission());
        }
        for (String name : List.of("modrinth", "modrinthHead", "curseforge", "curseforgeHead")) {
            assertFalse(YmclResourceProxyController.class.getMethod(name, PluginHttpRequest.class).getAnnotation(PluginHttpEndpoint.class).wrapResult());
        }
    }
}
