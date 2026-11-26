package online.yudream.plugin.qqbotautomation.infrastructure.media;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class BoundedMediaHttpTest {
    @TempDir Path directory;

    @Test void mobileShareAgentAndPlaybackHostStayPlatformBound() {
        assertTrue(BoundedMediaHttp.userAgent(URI.create("https://www.iesdouyin.com/share/video/123/?is_lite=1")).contains("Mobile"));
        assertFalse(BoundedMediaHttp.userAgent(URI.create("https://www.bilibili.com/video/BV1QC3G6DEKX")).contains("Mobile"));
        assertDoesNotThrow(() -> BoundedMediaHttp.validate(URI.create("https://aweme.snssdk.com/aweme/v1/playwm/?video_id=test")));
        assertThrows(IllegalArgumentException.class, () -> BoundedMediaHttp.validate(URI.create("https://other.snssdk.com/private")));
        assertThrows(IllegalArgumentException.class, () -> BoundedMediaHttp.validate(URI.create("https://aweme.snssdk.com.attacker.test/private")));
    }

    @Test void anonymousCookiesSurviveRedirectsButStayOnTheirOrigin() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/visit", exchange -> {
            exchange.getResponseHeaders().add("Set-Cookie", "buvid3=anonymous-visitor; Path=/; HttpOnly");
            exchange.getResponseHeaders().add("Location", "/api");
            exchange.sendResponseHeaders(302, -1); exchange.close();
        });
        server.createContext("/api", exchange -> {
            byte[] bytes = String.valueOf(exchange.getRequestHeaders().getFirst("Cookie")).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        try (var http = new BoundedMediaHttp(uri -> { })) {
            int port = server.getAddress().getPort();
            var response = http.get(URI.create("http://localhost:" + port + "/visit"), "", 1024);
            assertTrue(response.text().contains("buvid3=anonymous-visitor"));
            assertEquals("/api", response.uri().getPath());
            assertEquals("null", http.get(URI.create("http://127.0.0.1:" + port + "/api"), "", 1024).text());
        } finally { server.stop(0); }
    }

    @Test void validatesEveryRedirectBeforeOpeningTheNextConnection() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/start", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://blocked.invalid/private");
            exchange.sendResponseHeaders(302, -1); exchange.close();
        });
        server.start();
        List<URI> validated = new ArrayList<>();
        try (var http = new BoundedMediaHttp(uri -> {
            validated.add(uri);
            if (uri.getHost().equals("blocked.invalid")) throw new IllegalArgumentException("blocked");
        })) {
            assertThrows(IllegalArgumentException.class, () -> http.get(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/start"), "", 1024));
            assertEquals(2, validated.size());
        } finally { server.stop(0); }
    }

    @Test void rejectedResponseNeverOverwritesTargetOrHidesHttpStatus() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/x/player/wbi/playurl", exchange -> {
            exchange.sendResponseHeaders(412, 0);
            try (var output = exchange.getResponseBody()) { output.write(new byte[4096]); }
        });
        server.start();
        Path target = directory.resolve("media.mp4");
        Files.writeString(target, "original");
        try (var http = new BoundedMediaHttp(uri -> { })) {
            var error = assertThrows(MediaHttpException.class, () -> http.download(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/x/player/wbi/playurl?w_rid=do-not-log"), "", 10, target));
            assertEquals(412, error.status());
            assertTrue(error.getMessage().contains("播放地址"));
            assertFalse(error.getMessage().contains("do-not-log"));
            assertEquals("original", Files.readString(target));
        } finally { server.stop(0); }
    }

    @Test void successfulDownloadsKeepTheirByteLimit() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/media", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) { output.write(new byte[4096]); }
        });
        server.start();
        try (var http = new BoundedMediaHttp(uri -> { })) {
            var error = assertThrows(IllegalStateException.class, () -> http.download(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/media"), "", 10, directory.resolve("too-large")));
            assertTrue(error.getMessage().contains("大小上限"));
        } finally { server.stop(0); }
    }
}
