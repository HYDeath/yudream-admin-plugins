package online.yudream.base.plugin.ymcl.infrastructure.pds;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.hash;
import static org.junit.jupiter.api.Assertions.*;

/** 显式启用才上传一个独立的微型测试对象，不修改或删除已有文件。 */
@EnabledIfEnvironmentVariable(named = "YUDREAM_YMCL_PDS_LIVE_TEST", matches = "true")
class YmclPdsLiveSmokeTest {
    @TempDir Path temp;

    @Test
    void uploadDeduplicateSignAndDownloadWithRange() throws Exception {
        var config = YmclPdsConfig.fromEnvironment();
        assertTrue(config.enabled());
        byte[] content = "YuDream YMCL PDS integration smoke 0.14.0 2026-11-02\n".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(temp.resolve("ymcl-pds-smoke.txt"), content);
        String sha512 = hash(content, "SHA-512"), sha1 = hash(content, "SHA-1");
        String agent = System.getenv().getOrDefault("YUDREAM_YMCL_PDS_TEST_USER_AGENT", "YuDream-YMCL-PDS-Smoke/1.0");
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
             var client = new YmclPdsClient(config, http, URI.create("https://" + config.domainId() + ".api.aliyunfile.com"),
                     uri -> "https".equals(uri.getScheme()) && uri.getHost().endsWith(".aliyunfile.com"), agent)) {
            var stored = client.upload(file, sha512, sha1, content.length);
            assertEquals(stored.fileId(), client.upload(file, sha512, sha1, content.length).fileId());
            var link = client.downloadLink(stored.fileId());
            var request = HttpRequest.newBuilder(URI.create(link.url())).timeout(Duration.ofSeconds(45))
                    .header("Range", "bytes=0-0").GET().build();
            var range = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(206, range.statusCode());
            assertArrayEquals(new byte[]{content[0]}, range.body());
            var full = http.send(HttpRequest.newBuilder(URI.create(link.url())).timeout(Duration.ofSeconds(45)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, full.statusCode());
            assertEquals(sha512, hash(full.body(), "SHA-512"));
            System.out.println("PDS live smoke OK: upload, same-file reuse, signed GET, Range 206, SHA512 verified; bytes=" + content.length);
        }
    }
}
