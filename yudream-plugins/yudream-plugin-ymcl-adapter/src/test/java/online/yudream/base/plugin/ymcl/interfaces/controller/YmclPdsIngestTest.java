package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsIngestTest {
    final Documents documents = new Documents();
    {
        // 本类只测 PDS 加速与回源；登录要求另见 YmclPackLoginAndFeaturesTest。
        documents.save("ymcl_config", "domain", java.util.Map.of(
                online.yudream.base.plugin.ymcl.application.service.YmclDistributionAccess.LOGIN_REQUIRED_KEY, false));
    }
    final FileStore files = new FileStore();
    final Remote remote = new Remote();
    final byte[] mod = "jar-resource".getBytes();
    final String sha = hash(mod, "SHA-512");
    final YmclPdsMirrorService mirrors = new YmclPdsMirrorService(documents, files, remote,
            (hash, size, urls, destination) -> Files.write(destination, mod), "test-drive", 1024,
            "https://downloads.example.com");
    final YmclMipPacksController controller = new YmclMipPacksController(files, documents, new YmclEventBus(), mirrors);

    PluginHttpRequest request(String method, String path, Map<String, PluginHttpPart> parts) {
        return new PluginHttpRequest(method, path, Map.of("Host", List.of("admin.example.com"),
                "X-Forwarded-Proto", List.of("https")), Map.of(), "", parts, null);
    }

    PluginHttpPart part(String name, String content) { return new PluginHttpPart(name, null, "text/plain", content.getBytes()); }

    byte[] archive() throws Exception {
        Map<String, Object> index = Map.of("formatVersion", 1, "game", "minecraft", "versionId", "1.0",
                "name", "pack", "dependencies", Map.of("minecraft", "1.20.1", "fabric-loader", "0.16.0"),
                "files", List.of(Map.of("path", "mods/resource.jar", "fileSize", mod.length,
                        "hashes", Map.of("sha512", sha, "sha1", hash(mod, "SHA-1")),
                        "env", Map.of("client", "required", "server", "optional"),
                        "downloads", List.of("https://cdn.modrinth.com/resource.jar"))));
        Map<String, byte[]> members = new LinkedHashMap<>();
        members.put("modrinth.index.json", JSON.writeValueAsBytes(index));
        members.put("overrides/config/local.txt", "local-config".getBytes());
        members.put("mip.json", "{\"policies\":[{\"policy\":\"managed\",\"files\":[\"config/**\"]}]}".getBytes());
        members.put("server-overrides/server.properties", "server-only".getBytes());
        return zip(members);
    }

    @Test
    void fullIngestRewritesRetainedArchiveAndMirrorsOnlyVerifiedResources() throws Exception {
        byte[] original = archive();
        var response = controller.ingest(request("POST", "/mip/api/packs/demo/ingest", Map.of(
                "version", part("version", "1.0"), "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", original))));
        assertEquals(200, response.status());
        assertArrayEquals(original, files.data.get("packs/originals/demo@1.0.mrpack"));
        var archived = unzip(files.data.get("packs/demo@1.0.mrpack"));
        var index = JSON.readTree(archived.get("modrinth.index.json"));
        var resource = index.get("files").get(0);
        assertEquals("https://downloads.example.com/api/plugins/ymcl-adapter/mip/objects/" + sha,
                resource.get("downloads").get(0).asText());
        assertEquals("https://cdn.modrinth.com/resource.jar", resource.get("downloads").get(1).asText());
        assertEquals("optional", resource.get("env").get("server").asText());
        assertEquals(hash(mod, "SHA-1"), resource.get("hashes").get("sha1").asText());
        assertArrayEquals(unzip(original).get("mip.json"), archived.get("mip.json"));
        assertArrayEquals(unzip(original).get("server-overrides/server.properties"), archived.get("server-overrides/server.properties"));
        assertArrayEquals("local-config".getBytes(), archived.get("overrides/config/local.txt"));

        var getPack = request("GET", "/mip/api/packs/demo/versions/1.0/mrpack", Map.of());
        assertArrayEquals(files.data.get("packs/demo@1.0.mrpack"), (byte[]) controller.packMrpack(getPack).body());
        var getObject = request("GET", "/mip/objects/" + sha, Map.of());
        assertEquals("https://cdn.modrinth.com/resource.jar", controller.object(getObject).headers().get("Location"), "同步前回原站");
        var getManifest = request("GET", "/mip/api/packs/demo/manifest/1.0", Map.of());
        assertEquals(1, firstModSources(controller.manifest(getManifest).body()).size());

        mirrors.processPending();
        assertEquals(2, remote.uploadCalls, "外部引用和本地 override 都同步");
        assertArrayEquals(mod, remote.data.get(sha));
        assertEquals(2, firstModSources(controller.manifest(getManifest).body()).size());
        var download = controller.object(getObject);
        assertEquals(302, download.status());
        assertEquals("no-store", download.headers().get("Cache-Control"));
        assertTrue(download.headers().get("Location").startsWith("https://test.data.aliyunfile.com/"));
        int links = remote.linkCalls;
        var head = controller.objectHead(request("HEAD", "/mip/objects/" + sha, Map.of()));
        assertEquals(200, head.status());
        assertEquals(String.valueOf(mod.length), head.headers().get("Content-Length"));
        assertEquals(0, ((byte[]) head.body()).length);
        assertEquals(links, remote.linkCalls, "HEAD 不请求 GET 签名 URL");
    }

    @Test
    void deltaReusesInheritedObjectsAndAcceleratesNewBinaryContent() throws Exception {
        controller.ingest(request("POST", "/mip/api/packs/demo/ingest", Map.of("version", part("version", "1.0"),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", archive()))));
        mirrors.processPending();
        String delta = JSON.writeValueAsString(Map.of("baseVersion", "1.0", "version", "1.1",
                "changed", List.of(Map.of("path", "config/local.txt")),
                "moved", List.of(Map.of("from", "mods/resource.jar", "to", "mods/renamed.jar"))));
        var response = controller.ingestDelta(request("POST", "/mip/api/packs/demo/ingest/delta", Map.of(
                "delta", part("delta", delta), "file0", new PluginHttpPart("file0", "local.txt", "text/plain", "changed-config".getBytes()))));
        assertEquals(200, response.status());
        mirrors.processPending();
        assertEquals(3, remote.uploadCalls, "移动不重传，新增摘要只传一次");
        var responsePack = controller.packMrpack(request("GET", "/mip/api/packs/demo/versions/1.1/mrpack", Map.of()));
        assertEquals(200, responsePack.status());
        var index = JSON.readTree(unzip((byte[]) responsePack.body()).get("modrinth.index.json"));
        assertEquals(1, index.get("files").size(), "完整增量归档在发布时固定，新配置直接放 overrides");
        assertArrayEquals("changed-config".getBytes(), unzip((byte[]) responsePack.body()).get("overrides/config/local.txt"));
        for (var file : index.get("files")) assertTrue(file.get("downloads").get(0).asText().contains("/mip/objects/"));
    }

    @Test
    void pdsControlPlaneFailureFallsBackToLocalRangeAndOriginalSource() throws Exception {
        controller.ingest(request("POST", "/mip/api/packs/demo/ingest", Map.of("version", part("version", "1.0"),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", archive()))));
        mirrors.processPending();
        remote.failLink = true;
        assertEquals("https://cdn.modrinth.com/resource.jar", controller.object(request("GET", "/mip/objects/" + sha, Map.of())).headers().get("Location"));
        String localHash = hash("local-config".getBytes(), "SHA-512");
        var range = new PluginHttpRequest("GET", "/mip/objects/" + localHash,
                Map.of("Range", List.of("bytes=2-5")), Map.of(), "", null);
        var response = controller.object(range);
        assertEquals(206, response.status());
        assertEquals("bytes 2-5/12", response.headers().get("Content-Range"));
        assertEquals("cal-", new String((byte[]) response.body()));
        assertEquals(400, controller.object(request("GET", "/mip/objects/../../secret", Map.of())).status());
    }

    @Test
    void allPdsAdminOperationsRequirePublishPermissionAndObjectRoutesRemainPublic() {
        for (var method : YmclPdsAdminController.class.getDeclaredMethods()) {
            PluginHttpEndpoint endpoint = method.getAnnotation(PluginHttpEndpoint.class);
            if (endpoint != null) assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION, endpoint.permission());
        }
    }

    List<?> firstModSources(Object body) {
        return YmclPdsMirrorService.maps(((Map<?, ?>) body).get("files")).stream()
                .filter(entry -> "mods/resource.jar".equals(entry.get("path")))
                .map(entry -> (List<?>) entry.get("sources")).findFirst().orElseThrow();
    }
}
