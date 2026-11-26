package online.yudream.base.plugin.mcwiki.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** MojangClient 的下载超时与失败诊断：小文件 30 秒默认值保留，大文件可指定超时，失败信息带 URL 与 HTTP 状态。 */
class MojangClientTest {
    private HttpServer server;
    private MojangClient client;

    private String start(int status, byte[] body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/file", exchange -> {
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        client = new MojangClient(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), new ObjectMapper());
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/file";
    }

    @AfterEach void stop() { if (server != null) server.stop(0); }

    @Test void defaultTimeoutStaysAtThirtySecondsForSmallFiles() {
        assertEquals(Duration.ofSeconds(30), MojangClient.DEFAULT_TIMEOUT);
    }

    @Test void downloadsBytesWithExplicitTimeout() throws Exception {
        byte[] body = "asset-bytes".getBytes(StandardCharsets.UTF_8);
        String url = start(200, body);
        assertArrayEquals(body, client.download(url, Duration.ofMinutes(10)));
        assertArrayEquals(body, client.download(url), "单参数重载沿用 30 秒默认超时");
    }

    @Test void nonSuccessStatusThrowsDownloadExceptionWithUrlAndStatus() throws Exception {
        String url = start(404, "not found".getBytes(StandardCharsets.UTF_8));
        MojangClient.DownloadException ex = assertThrows(MojangClient.DownloadException.class, () -> client.download(url, Duration.ofMinutes(10)));
        assertEquals(404, ex.status());
        assertEquals(url, ex.url());
        assertTrue(ex.describe().contains("HTTP 404"), "诊断信息必须带 HTTP 状态");
        assertTrue(ex.describe().contains(url), "诊断信息必须带来源 URL");
    }
}
