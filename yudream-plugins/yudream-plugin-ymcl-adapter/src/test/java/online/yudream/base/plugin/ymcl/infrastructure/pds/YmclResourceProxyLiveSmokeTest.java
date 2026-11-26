package online.yudream.base.plugin.ymcl.infrastructure.pds;

import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;
import online.yudream.base.plugin.ymcl.application.service.YmclResourceProxyService;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceRequest;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclResourceProxyController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** 显式启用时，缓存指定的一个 <=256KiB 公开 MR / CF 资源；不删除或覆盖其它对象。 */
@EnabledIfEnvironmentVariable(named = "YUDREAM_YMCL_PROXY_LIVE_TEST", matches = "true")
class YmclResourceProxyLiveSmokeTest {
    @Test
    void officialResourceBecomesClassifiedPdsRedirectAndSupportsRange() throws Exception {
        var pds = YmclPdsConfig.fromEnvironment();
        assertTrue(pds.enabled());
        var documents = new Documents();
        var config = YmclResourceProxyConfig.fromEnvironment();
        String path = System.getenv("YUDREAM_YMCL_PROXY_TEST_PATH");
        assertNotNull(path);
        var identity = YmclResourceRequest.fromPluginPath(path);
        boolean modrinth = identity.provider().equals("modrinth");
        var official = new YmclResourceCatalogClient(config);
        try (var mirrors = new YmclPdsMirrorService(documents, new FileStore(), new YmclPdsClient(pds),
                new YmclSourceDownloader(pds.sourceHosts(), pds.maxObjectBytes()), pds.targetId(), pds.maxObjectBytes(), "");
             var resources = new YmclResourceProxyService(documents, mirrors, request -> {
                 var metadata = official.resolve(request);
                 assertEquals(identity.provider(), metadata.provider());
                 assertTrue(metadata.size() <= 262144, "真实测试文件上限 256KiB");
                 return metadata;
             }, new YmclSourceDownloader(pds.sourceHosts(), 262144), pds.targetId(), 262144, 4);
             var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()) {
            var controller = new YmclResourceProxyController(resources, null, "public");
            var request = new PluginHttpRequest("GET", path, Map.of(), Map.of(), "", Map.of(), null);
            var cold = modrinth ? controller.modrinth(request) : controller.curseforge(request);
            assertEquals(302, cold.status());
            assertEquals(identity.sourceUrl(), cold.headers().get("Location"));
            var coldRange = http.send(HttpRequest.newBuilder(URI.create(cold.headers().get("Location")))
                            .timeout(Duration.ofSeconds(45)).header("Range", "bytes=0-0").GET().build(),
                    info -> YmclSourceDownloader.limited(HttpResponse.BodySubscribers.ofByteArray(), 262144));
            assertEquals(206, coldRange.statusCode());
            assertEquals(1, coldRange.body().length);
            resources.processPending();
            var page = resources.resourcePage(1, 4, identity.provider(), null, null, null);
            var resource = (Map<?, ?>) ((List<?>) page.get("items")).getFirst();
            assertEquals("ready", resource.get("status"), String.valueOf(resource.get("error")));
            assertTrue(String.valueOf(resource.get("categoryPath")).startsWith("resources/" + identity.provider() + "/"));
            var warm = modrinth ? controller.modrinth(request) : controller.curseforge(request);
            assertEquals(302, warm.status());
            assertEquals("hit", warm.headers().get("X-YMCL-Cache"));
            var url = URI.create(warm.headers().get("Location"));
            var range = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(45))
                    .header("Range", "bytes=0-0").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, range.statusCode());
            assertEquals(1, range.body().length);
            var full = http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(45)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, full.statusCode());
            assertEquals(resource.get("sha512"), hash(full.body(), "SHA-512"));
            assertEquals(resource.get("sha1"), hash(full.body(), "SHA-1"));
            var headRequest = new PluginHttpRequest("HEAD", path, Map.of(), Map.of(), "", Map.of(), null);
            var head = modrinth ? controller.modrinthHead(headRequest) : controller.curseforgeHead(headRequest);
            assertEquals(200, head.status());
            assertEquals(String.valueOf(full.body().length), head.headers().get("Content-Length"));
            System.out.println(identity.provider() + " → PDS live smoke OK: official metadata, SHA1 + SHA512 verification, classified upload, 302 hit, HEAD 200, Range 206; bytes=" + full.body().length);
        } finally { official.close(); }
    }
}
