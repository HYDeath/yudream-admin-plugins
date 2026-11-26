package online.yudream.base.plugin.ymcl.application.service;

import online.yudream.base.plugin.ymcl.domain.resource.*;
import online.yudream.base.plugin.ymcl.domain.storage.YmclMirrorSourceReader;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.hash;
import static org.junit.jupiter.api.Assertions.*;

class YmclResourceProxyServiceTest {
    static final byte[] CONTENT = "verified-provider-file".getBytes();
    static final String SHA512 = hash(CONTENT, "SHA-512"), SHA1 = hash(CONTENT, "SHA-1");
    static final YmclResourceRequest MR = YmclResourceRequest.modrinth("AABBCCDD", "IIJJKKLL", "mod+test.jar");
    static final YmclResourceRequest CF = YmclResourceRequest.curseforge("1234", "567", "mod.jar");

    static YmclResourceMetadata metadata(YmclResourceRequest request) {
        return new YmclResourceMetadata(request.provider(), request.provider().equals("modrinth") ? request.projectId() : "42",
                request.versionId(), request.filename(), "Demo", "mod", List.of("technology"), List.of("1.21.1"), List.of("fabric"),
                request.provider().equals("modrinth") ? SHA512 : null, SHA1, CONTENT.length, List.of(request.sourceUrl()));
    }

    static class Fixture implements AutoCloseable {
        final Documents docs = new Documents();
        final Remote remote = new Remote();
        final FileStore files = new FileStore();
        final AtomicInteger resolves = new AtomicInteger(), downloads = new AtomicInteger();
        final YmclPdsMirrorService mirrors = new YmclPdsMirrorService(docs, files, remote,
                (hash, size, urls, file) -> Files.write(file, CONTENT), "drive", 1024, "");
        byte[] downloaded = CONTENT;
        boolean deny;
        final YmclResourceCatalog catalog = request -> {
            resolves.incrementAndGet();
            if (deny) throw new IOException("resource_distribution_disabled");
            return metadata(request);
        };
        final YmclMirrorSourceReader reader = new YmclMirrorSourceReader() {
            public void download(String hash, long size, List<String> urls, Path destination) throws IOException {
                downloadVerified(hash, null, size, urls, destination);
            }
            public void downloadVerified(String hash, String sha1, long size, List<String> urls, Path destination) throws IOException {
                downloads.incrementAndGet();
                Files.write(destination, downloaded);
            }
        };
        final YmclResourceProxyService service = new YmclResourceProxyService(docs, mirrors, catalog, reader, "drive", 1024, 2);
        public void close() { service.close(); mirrors.close(); }
    }

    @Test
    void coldRequestFillsOnceAndRestartRedirectsWithoutRefetching() throws Exception {
        try (var f = new Fixture()) {
            assertEquals("miss", f.service.download(MR, true).status());
            assertEquals(0, f.docs.count("ymcl_pds_resources"), "HEAD 不启动填充");
            assertEquals(MR.sourceUrl(), f.service.download(MR, false).url());
            for (int i = 0; i < 10; i++) assertEquals("pending", f.service.download(MR, false).status());
            assertEquals(1, f.docs.count("ymcl_pds_resources"));
            assertEquals(0, f.resolves.get(), "请求线程不访问上游");
            f.service.processPending();
            assertEquals(1, f.resolves.get());
            assertEquals(1, f.downloads.get());
            assertEquals(1, f.remote.uploadCalls);
            assertEquals("resources/modrinth/mod/AABBCCDD/IIJJKKLL", f.remote.categoryPath);
            assertEquals("hit", f.service.download(MR, false).status());
            int links = f.remote.linkCalls;
            var head = f.service.download(MR, true);
            assertNull(head.url());
            assertEquals(CONTENT.length, head.size());
            assertEquals(links, f.remote.linkCalls, "HEAD 不使用 GET 签名链接");
            try (var restarted = new YmclResourceProxyService(f.docs, f.mirrors, request -> {
                fail("缓存命中不调用官方 API"); return null;
            }, f.reader, "drive", 1024, 2)) {
                restarted.processPending();
                assertEquals("hit", restarted.download(MR, false).status());
                assertEquals(1, f.downloads.get());
            }
            var page = f.service.resourcePage(1, 10, "modrinth", "mod", "ready", "demo");
            assertEquals(1L, page.get("total"));
            assertEquals(0L, f.service.resourcePage(1, 10, "curseforge", null, null, null).get("total"));
            assertFalse(page.toString().contains("signature="));
        }
    }

    @Test
    void curseforgeSha1BecomesSha512AndReusesMrpackObject() throws Exception {
        try (var f = new Fixture()) {
            f.service.download(CF, false);
            f.service.processPending();
            assertEquals("hit", f.service.download(CF, false).status());
            assertEquals(SHA512, f.service.download(CF, false).sha512());
            assertEquals("resources/curseforge/mod/42/1234567", f.remote.categoryPath);
            f.service.download(MR, false);
            f.service.processPending();
            assertEquals(1, f.downloads.get(), "MR SHA512 已在 CAS 中，无需重新下载同内容");
            assertEquals(1, f.remote.uploadCalls);
            assertEquals("hit", f.service.download(MR, false).status());
        }
    }

    @Test
    void integrityFailureNeverPublishesAndAdminRetryRecovers() throws Exception {
        try (var f = new Fixture()) {
            f.downloaded = CONTENT.clone();
            f.downloaded[0] ^= 1;
            f.service.download(CF, false);
            f.service.processPending();
            assertEquals(0, f.remote.uploadCalls);
            assertEquals(CF.sourceUrl(), f.service.download(CF, false).url());
            assertEquals(1L, f.service.resourcePage(1, 20, null, null, "failed", null).get("total"));
            int downloads = f.downloads.get();
            f.service.processPending();
            assertEquals(downloads, f.downloads.get(), "失败后退避");
            assertTrue(f.service.retry(CF.id()));
            f.downloaded = CONTENT;
            f.service.processPending();
            assertEquals("hit", f.service.download(CF, false).status());
        }
    }

    @Test
    void queueIsBoundedAndDistributionOptOutNeverCaches() throws Exception {
        try (var f = new Fixture()) {
            f.deny = true;
            f.service.download(MR, false);
            f.service.download(CF, false);
            var other = YmclResourceRequest.modrinth("OTHER", "VERSION", "file.jar");
            assertEquals("busy", f.service.download(other, false).status());
            assertEquals(2, f.docs.count("ymcl_pds_resources"));
            f.service.processPending();
            assertEquals(0, f.downloads.get());
            assertEquals(0, f.remote.uploadCalls);
            assertEquals(2L, f.service.resourcePage(1, 20, null, null, "blocked", null).get("total"));
            f.service.processPending();
            assertEquals(2, f.resolves.get(), "blocked 不自动重试");
            assertEquals("pending", f.service.download(other, false).status(), "blocked 释放队列容量");
        }
    }

    @Test
    void recoversInterruptedFillAndStopsAfterFiveFailures() throws Exception {
        try (var f = new Fixture()) {
            f.service.download(MR, false);
            String id = "drive:" + MR.id();
            var row = f.docs.findById("ymcl_pds_resources", id).orElseThrow();
            row.put("status", "syncing");
            f.docs.save("ymcl_pds_resources", id, row);
            f.service.processPending();
            assertEquals("hit", f.service.download(MR, false).status());
            try (var broken = new YmclResourceProxyService(f.docs, f.mirrors,
                    request -> { throw new IOException("resource_api_http_503"); }, f.reader, "drive", 1024, 2)) {
                broken.download(CF, false);
                String key = "drive:" + CF.id();
                for (int i = 0; i < 6; i++) {
                    var job = f.docs.findById("ymcl_pds_resources", key).orElseThrow();
                    job.put("nextAttemptAt", "0");
                    f.docs.save("ymcl_pds_resources", key, job);
                    broken.processPending();
                }
                assertEquals(5L, Long.parseLong(String.valueOf(f.docs.findById("ymcl_pds_resources", key).orElseThrow().get("attempts"))));
                assertTrue(broken.retry(CF.id()));
            }
        }
    }
}
