package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.storage.PluginFileStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MIP 分批对象上传通道（0.16.0）：探测端点、分块拼接校验、去重与
 * delta 仅带 sha512 的装配路径。
 */
class YmclMipObjectsIngestTest {

    private static final long CHUNK = 8L * 1024 * 1024;

    /** 内存版对象存储（同键覆盖写，缺失读取抛错，匹配宿主语义）。 */
    private static final class MemoryFiles implements PluginFileStore {
        final Map<String, byte[]> objects = new TreeMap<>();

        @Override
        public String put(String objectKey, InputStream inputStream, long contentLength, String contentType) {
            try {
                objects.put(objectKey, inputStream.readAllBytes());
            } catch (IOException error) {
                throw new IllegalStateException(error);
            }
            return objectKey;
        }

        @Override
        public PluginStoredFile get(String objectKey) {
            byte[] bytes = objects.get(objectKey);
            if (bytes == null) {
                throw new IllegalStateException("文件不存在");
            }
            return new PluginStoredFile(objectKey, "application/octet-stream",
                    (long) bytes.length, new ByteArrayInputStream(bytes));
        }

        @Override
        public void delete(String objectKey) {
            objects.remove(objectKey);
        }
    }

    private static final class MemoryDocuments implements PluginDocumentStore {
        final Map<String, Map<String, Object>> docs = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            docs.put(collection + "/" + id, document);
            return document;
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(docs.get(collection + "/" + id));
        }

        @Override
        public List<Map<String, Object>> findAll(String collection, int page, int size) {
            return List.of();
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value,
                                                     int page, int size) {
            return List.of();
        }

        @Override
        public long count(String collection) {
            return docs.size();
        }

        @Override
        public void delete(String collection, String id) {
            docs.remove(collection + "/" + id);
        }
    }

    private static String sha512(byte[] bytes) {
        try {
            StringBuilder hex = new StringBuilder();
            for (byte item : MessageDigest.getInstance("SHA-512").digest(bytes)) {
                hex.append(String.format("%02x", item));
            }
            return hex.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static PluginHttpRequest request(String path, Map<String, PluginHttpPart> parts) {
        return new PluginHttpRequest("POST", path, Map.of(), Map.of(), null, parts, null);
    }

    private static PluginHttpPart text(String body) {
        return new PluginHttpPart("objects", null, "text/plain",
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static PluginHttpPart binary(String name, byte[] bytes) {
        return new PluginHttpPart(name, name, "application/octet-stream", bytes);
    }

    private static YmclMipPacksController controller(MemoryFiles files, MemoryDocuments documents) {
        return new YmclMipPacksController(files, documents, new YmclEventBus());
    }

    @Test
    void limitsProbeReturnsChunkBytes() {
        MemoryFiles files = new MemoryFiles();
        PluginHttpResponse response = controller(files, new MemoryDocuments())
                .ingestObjectsLimits(request("/mip/api/packs/p1/ingest/objects", Map.of()));
        assertEquals(200, response.status());
        assertEquals(8388608L, ((Number) ((Map<?, ?>) response.body()).get("chunkBytes")).longValue());
    }

    @Test
    void chunkedUploadAssemblesAndDeduplicates() {
        MemoryFiles files = new MemoryFiles();
        YmclMipPacksController controller = controller(files, new MemoryDocuments());
        byte[] content = new byte[(int) CHUNK + 5];
        Arrays.fill(content, (byte) 7);
        String digest = sha512(content);
        String path = "/mip/api/packs/p1/ingest/objects";

        Map<String, PluginHttpPart> first = new LinkedHashMap<>();
        first.put("objects", text("[{\"sha512\":\"" + digest + "\",\"size\":" + content.length
                + ",\"chunk\":0}]"));
        first.put("file0", binary("file0", Arrays.copyOfRange(content, 0, (int) CHUNK)));
        assertEquals(200, controller.ingestObjects(request(path, first)).status());
        assertTrue(files.objects.containsKey("ingest-parts/" + digest + "/0"));
        assertFalse(files.objects.containsKey("cas/" + digest));

        Map<String, PluginHttpPart> second = new LinkedHashMap<>();
        second.put("objects", text("[{\"sha512\":\"" + digest + "\",\"size\":" + content.length
                + ",\"chunk\":1}]"));
        second.put("file0", binary("file0", Arrays.copyOfRange(content, (int) CHUNK, content.length)));
        PluginHttpResponse done = controller.ingestObjects(request(path, second));
        assertEquals(200, done.status(), String.valueOf(done.body()));
        assertEquals(1, ((Number) ((Map<?, ?>) done.body()).get("accepted")).intValue());
        assertArrayEquals(content, files.objects.get("cas/" + digest));
        assertNull(files.objects.get("ingest-parts/" + digest + "/0"));
        assertNull(files.objects.get("ingest-parts/" + digest + "/1"));

        // 同摘要再来一次：跳过写入但 accepted 仍计 1。
        PluginHttpResponse again = controller.ingestObjects(request(path, second));
        assertEquals(200, again.status());
        assertEquals(1, ((Number) ((Map<?, ?>) again.body()).get("accepted")).intValue());
    }

    @Test
    void chunkLengthMismatchIsRejected() {
        MemoryFiles files = new MemoryFiles();
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        String digest = sha512(content);
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        parts.put("objects", text("[{\"sha512\":\"" + digest + "\",\"size\":4}]"));
        parts.put("file0", binary("file0", content));
        PluginHttpResponse response = controller(files, new MemoryDocuments())
                .ingestObjects(request("/mip/api/packs/p1/ingest/objects", parts));
        assertEquals(400, response.status());
        assertEquals("size_mismatch", ((Map<?, ?>) response.body()).get("error"));
        assertNull(files.objects.get("cas/" + digest));
    }

    @Test
    void digestMismatchDiscardsPartials() {
        MemoryFiles files = new MemoryFiles();
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        parts.put("objects", text("[{\"sha512\":\"" + "a".repeat(128) + "\",\"size\":5}]"));
        parts.put("file0", binary("file0", content));
        PluginHttpResponse response = controller(files, new MemoryDocuments())
                .ingestObjects(request("/mip/api/packs/p1/ingest/objects", parts));
        assertEquals(400, response.status());
        assertEquals("hash_mismatch", ((Map<?, ?>) response.body()).get("error"));
        assertNull(files.objects.get("ingest-parts/" + "a".repeat(128) + "/0"));
    }

    @Test
    void deltaAcceptsEntryBackedByCasAndRejectsUnknownObject() {
        MemoryFiles files = new MemoryFiles();
        MemoryDocuments documents = new MemoryDocuments();
        YmclMipPacksController controller = controller(files, documents);
        byte[] content = "payload".getBytes(StandardCharsets.UTF_8);
        String digest = sha512(content);
        files.objects.put("cas/" + digest, content);

        Map<String, Object> baseManifest = new LinkedHashMap<>();
        baseManifest.put("files", new ArrayList<>());
        documents.save("ymcl_pack_versions", "p1@1.0.0", Map.of("manifest", baseManifest));

        String delta = "{\"baseVersion\":\"1.0.0\",\"version\":\"1.0.1\",\"changed\":["
                + "{\"path\":\"mods/a.jar\",\"sha512\":\"" + digest + "\",\"size\":7}]}";
        Map<String, PluginHttpPart> parts = new LinkedHashMap<>();
        parts.put("delta", new PluginHttpPart("delta", null, "text/plain",
                delta.getBytes(StandardCharsets.UTF_8)));
        PluginHttpResponse response = controller.ingestDelta(
                request("/mip/api/packs/p1/ingest/delta", parts));
        assertEquals(200, response.status());

        String missing = "{\"baseVersion\":\"1.0.0\",\"version\":\"1.0.2\",\"changed\":["
                + "{\"path\":\"mods/b.jar\",\"sha512\":\"" + "b".repeat(128) + "\",\"size\":7}]}";
        Map<String, PluginHttpPart> missingParts = new LinkedHashMap<>();
        missingParts.put("delta", new PluginHttpPart("delta", null, "text/plain",
                missing.getBytes(StandardCharsets.UTF_8)));
        PluginHttpResponse rejected = controller.ingestDelta(
                request("/mip/api/packs/p1/ingest/delta", missingParts));
        assertEquals(400, rejected.status());
        assertEquals("missing_object", ((Map<?, ?>) rejected.body()).get("error"));
        assertNotNull(documents.findById("ymcl_pack_versions", "p1@1.0.0").orElse(null));
    }
}
