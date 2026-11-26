package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.ymcl.domain.storage.YmclMirrorSourceReader;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.hash;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsMirrorServiceTest {
    final YmclPdsTestSupport.Documents documents = new YmclPdsTestSupport.Documents();
    final YmclPdsTestSupport.FileStore files = new YmclPdsTestSupport.FileStore();
    final YmclPdsTestSupport.Remote remote = new YmclPdsTestSupport.Remote();
    final byte[] content = "resource".getBytes();
    final String sha = hash(content, "SHA-512");

    YmclPdsMirrorService service(String target, YmclMirrorSourceReader reader) {
        return new YmclPdsMirrorService(documents, files, remote, reader, target, 1024, "");
    }

    Map<String, Object> local() {
        files.data.put("cas/" + sha, content);
        return Map.of("sha512", sha, "size", content.length, "sources", List.of(Map.of("type", "cas")));
    }

    @Test
    void recoversPersistentJobsAndDeduplicatesAcrossVersionsAndMoves() {
        var first = service("drive-a", (h, size, urls, temp) -> fail("local CAS must be used"));
        var entry = local();
        assertTrue(first.enqueue(entry, false));
        assertFalse(first.enqueue(entry, false));
        var restored = service("drive-a", (h, size, urls, temp) -> fail("local CAS must be used"));
        restored.processPending();
        assertEquals(1, remote.uploadCalls);
        assertEquals("ready", restored.ready(sha).orElseThrow().get("status"));
        assertFalse(restored.enqueue(entry, false));
        restored.processPending();
        assertEquals(1, remote.uploadCalls);
        assertTrue(service("drive-b", (h, size, urls, temp) -> {}).ready(sha).isEmpty(), "切换空间不能复用旧 fileId");
        assertTrue(restored.downloadUrl(sha).isPresent());
        assertTrue(restored.downloadUrl(sha).isPresent());
        assertEquals(1, remote.linkCalls, "短效 URL 只缓存在内存");
        assertFalse(documents.findAll("ymcl_pds_objects", 1, 20).toString().contains("signature"));
    }

    @Test
    void neverPublishesCorruptBytesAndSupportsExplicitRetry() {
        AtomicBoolean corrupt = new AtomicBoolean(true);
        var service = service("drive-a", (h, size, urls, temp) -> Files.write(temp,
                corrupt.get() ? "bad".getBytes() : content));
        service.enqueue(Map.of("sha512", sha, "size", content.length, "sources", List.of(
                Map.of("type", "http", "url", "https://cdn.modrinth.com/file.jar"))), false);
        service.processPending();
        assertEquals(0, remote.uploadCalls);
        assertTrue(service.ready(sha).isEmpty());
        assertEquals("failed", ((Map<?, ?>) ((List<?>) service.objectPage(1, 20, "failed").get("items")).getFirst()).get("status"));
        assertEquals("https://cdn.modrinth.com/file.jar", service.originalUrl(sha).orElseThrow());
        corrupt.set(false);
        assertTrue(service.retry(sha));
        service.processPending();
        assertArrayEquals(content, remote.data.get(sha));
        assertTrue(service.ready(sha).isPresent());
    }

    @Test
    void resumesAnInterruptedSyncAndClosesItsResources() {
        var service = service("drive-a", (h, size, urls, temp) -> {});
        service.enqueue(local(), false);
        var job = documents.findById("ymcl_pds_objects", "drive-a:" + sha).orElseThrow();
        job.put("status", "syncing");
        job.put("queueKey", "drive-a:syncing");
        documents.save("ymcl_pds_objects", "drive-a:" + sha, job);
        service.processPending();
        assertTrue(service.ready(sha).isPresent());
        service.start();
        service.close();
        assertTrue(remote.closed);
        assertFalse(service.enabled());
        assertTrue(service.downloadUrl(sha).isEmpty());
    }

    @Test
    void permanentFailureStopsAutomaticRetriesAfterFiveAttempts() {
        var service = service("drive-a", (h, size, urls, temp) -> {});
        service.enqueue(local(), false);
        remote.failUpload = true;
        for (int n = 0; n < 7; n++) {
            var job = documents.findById("ymcl_pds_objects", "drive-a:" + sha).orElseThrow();
            job.put("nextAttemptAt", "0");
            documents.save("ymcl_pds_objects", "drive-a:" + sha, job);
            service.processPending();
        }
        assertEquals(5, remote.uploadCalls);
        assertTrue(service.retry(sha));
        remote.failUpload = false;
        service.processPending();
        assertTrue(service.ready(sha).isPresent());
    }
}
