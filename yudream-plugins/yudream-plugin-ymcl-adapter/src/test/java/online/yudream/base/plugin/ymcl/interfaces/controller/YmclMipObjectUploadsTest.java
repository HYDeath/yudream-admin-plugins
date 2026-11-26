package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.FileStore;
import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.JSON;
import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.Documents;
import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.hash;
import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.zip;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MIP 分批对象上传通道：探测、分块落库、长度/摘要校验，以及 delta 在
 * 二进制已入 CAS 时只带 sha512 的回落路径。
 */
class YmclMipObjectUploadsTest {

    private final Documents documents = new Documents();
    private final FileStore files = new FileStore();
    private final YmclMipPacksController controller =
            new YmclMipPacksController(files, documents, new YmclEventBus());

    private static PluginHttpRequest request(String method, String path, Map<String, PluginHttpPart> parts) {
        return new PluginHttpRequest(method, path,
                Map.of("Host", List.of("admin.example.com"), "X-Forwarded-Proto", List.of("https")),
                Map.of(), "", parts, null);
    }

    private static PluginHttpPart text(String name, String value) {
        return new PluginHttpPart(name, null, "text/plain", value.getBytes());
    }

    private static PluginHttpPart binary(int index, byte[] bytes) {
        return new PluginHttpPart("file" + index, "chunk" + index, "application/octet-stream", bytes);
    }

    private static String objectsJson(List<Map<String, Object>> entries) throws Exception {
        return JSON.writeValueAsString(entries);
    }

    private static Map<String, Object> descriptor(String sha512, long size, long chunk) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("sha512", sha512);
        entry.put("size", size);
        entry.put("chunk", chunk);
        return entry;
    }

    @Test
    void probeReturnsLauncherChunkSize() {
        var response = controller.ingestObjectLimits(
                request("GET", "/mip/api/packs/demo/ingest/objects", Map.of()));
        assertEquals(200, response.status());
        // 必须是 JSON 数字：宿主把 Long 序列化成字符串，启动器用 as_u64 比对会判协议不兼容
        assertEquals(8388608, ((Map<?, ?>) response.body()).get("chunkBytes"));
        assertFalse(response.wrapped(), "协议端点保持裸 JSON");
    }

    @Test
    void chunkedUploadAssemblesObjectIntoCas() throws Exception {
        // 真实跨块：首块满 8 MiB，末块 5 字节（末块取余）。
        byte[] content = new byte[(int) online.yudream.base.plugin.ymcl.interfaces.support
                .YmclMipObjectUploads.CHUNK_BYTES + 5];
        for (int index = 0; index < content.length; index++) {
            content[index] = (byte) (index % 251);
        }
        String sha = hash(content, "SHA-512");
        int split = (int) online.yudream.base.plugin.ymcl.interfaces.support
                .YmclMipObjectUploads.CHUNK_BYTES;
        byte[] first = java.util.Arrays.copyOfRange(content, 0, split);
        byte[] second = java.util.Arrays.copyOfRange(content, split, content.length);

        var firstResponse = controller.ingestObjects(request("POST", "/mip/api/packs/demo/ingest/objects", Map.of(
                "objects", text("objects", objectsJson(List.of(descriptor(sha, content.length, 0)))),
                "file0", binary(0, first))));
        assertEquals(200, firstResponse.status());
        assertEquals(1, ((Map<?, ?>) firstResponse.body()).get("accepted"));
        assertFalse(files.data.containsKey("cas/" + sha), "未凑齐前不落 CAS");

        var secondResponse = controller.ingestObjects(request("POST", "/mip/api/packs/demo/ingest/objects", Map.of(
                "objects", text("objects", objectsJson(List.of(descriptor(sha, content.length, 1)))),
                "file0", binary(0, second))));
        assertEquals(200, secondResponse.status());
        assertArrayEquals(content, files.data.get("cas/" + sha), "按块序拼接后与原文一致");
        assertTrue(files.data.keySet().stream().noneMatch(key -> key.startsWith("tmp/")), "临时块清理");
    }

    @Test
    void declaredSizeMismatchIsRejected() throws Exception {
        byte[] content = "abc".getBytes();
        String sha = hash(content, "SHA-512");
        var response = controller.ingestObjects(request("POST", "/mip/api/packs/demo/ingest/objects", Map.of(
                "objects", text("objects", objectsJson(List.of(descriptor(sha, content.length + 1, 0)))),
                "file0", binary(0, content))));
        assertEquals(400, response.status());
        assertEquals("size_mismatch", ((Map<?, ?>) response.body()).get("error"));
    }

    @Test
    void hashMismatchIsRejectedAndChunksDropped() throws Exception {
        byte[] content = "not-the-declared-bytes".getBytes();
        String declared = hash("other-content".getBytes(), "SHA-512");
        var response = controller.ingestObjects(request("POST", "/mip/api/packs/demo/ingest/objects", Map.of(
                "objects", text("objects", objectsJson(List.of(descriptor(declared, content.length, 0)))),
                "file0", binary(0, content))));
        assertEquals(400, response.status());
        assertEquals("hash_mismatch", ((Map<?, ?>) response.body()).get("error"));
        assertFalse(files.data.containsKey("cas/" + declared));
        assertTrue(files.data.keySet().stream().noneMatch(key -> key.startsWith("tmp/")));
    }

    @Test
    void existingObjectIsAcceptedWithoutRewriting() throws Exception {
        byte[] content = "already-there".getBytes();
        String sha = hash(content, "SHA-512");
        files.data.put("cas/" + sha, content);
        var response = controller.ingestObjects(request("POST", "/mip/api/packs/demo/ingest/objects", Map.of(
                "objects", text("objects", objectsJson(List.of(descriptor(sha, content.length, 0)))),
                "file0", binary(0, content))));
        assertEquals(200, response.status());
        assertEquals(1, ((Map<?, ?>) response.body()).get("accepted"));
        assertArrayEquals(content, files.data.get("cas/" + sha));
    }

    @Test
    void deltaResolvesObjectsAlreadyInCasWithoutBinaryParts() throws Exception {
        byte[] pack = archive();
        assertEquals(200, controller.ingest(request("POST", "/mip/api/packs/demo/ingest", Map.of(
                "version", text("version", "1.0"),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", pack)))).status());

        byte[] local = "cas-local-config".getBytes();
        files.data.put("cas/" + hash(local, "SHA-512"), local);
        String delta = JSON.writeValueAsString(Map.of(
                "baseVersion", "1.0", "version", "1.1",
                "changed", List.of(Map.of("path", "config/local.txt",
                        "sha512", hash(local, "SHA-512"), "size", local.length))));
        var response = controller.ingestDelta(request("POST", "/mip/api/packs/demo/ingest/delta", Map.of(
                "delta", text("delta", delta))));
        assertEquals(200, response.status(), "只带 sha512 的条目从 CAS 建 manifest");
    }

    @Test
    void deltaWithoutBinaryOrCasRejectsMissingObject() throws Exception {
        byte[] pack = archive();
        assertEquals(200, controller.ingest(request("POST", "/mip/api/packs/demo/ingest", Map.of(
                "version", text("version", "1.0"),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", pack)))).status());

        String missing = hash("never-uploaded".getBytes(), "SHA-512");
        String delta = JSON.writeValueAsString(Map.of(
                "baseVersion", "1.0", "version", "1.1",
                "added", List.of(Map.of("path", "config/ghost.txt", "sha512", missing, "size", 7))));
        var response = controller.ingestDelta(request("POST", "/mip/api/packs/demo/ingest/delta", Map.of(
                "delta", text("delta", delta))));
        assertEquals(400, response.status());
        assertEquals("missing_object", ((Map<?, ?>) response.body()).get("error"));
    }

    @Test
    void objectUploadRoutesRequirePublishPermission() {
        for (var method : YmclMipPacksController.class.getDeclaredMethods()) {
            var endpoint = method.getAnnotation(online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint.class);
            if (endpoint != null && endpoint.path().endsWith("/ingest/objects")) {
                assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION, endpoint.permission());
            }
        }
    }

    private static byte[] archive() throws Exception {
        byte[] mod = "jar-resource".getBytes();
        Map<String, Object> index = Map.of("formatVersion", 1, "game", "minecraft", "versionId", "1.0",
                "name", "pack", "dependencies", Map.of("minecraft", "1.20.1", "fabric-loader", "0.16.0"),
                "files", List.of(Map.of("path", "mods/resource.jar", "fileSize", mod.length,
                        "hashes", Map.of("sha512", hash(mod, "SHA-512"), "sha1", hash(mod, "SHA-1")),
                        "env", Map.of("client", "required", "server", "optional"),
                        "downloads", List.of("https://cdn.modrinth.com/resource.jar"))));
        Map<String, byte[]> members = new LinkedHashMap<>();
        members.put("modrinth.index.json", JSON.writeValueAsBytes(index));
        members.put("overrides/config/local.txt", "local-config".getBytes());
        return zip(members);
    }
}
