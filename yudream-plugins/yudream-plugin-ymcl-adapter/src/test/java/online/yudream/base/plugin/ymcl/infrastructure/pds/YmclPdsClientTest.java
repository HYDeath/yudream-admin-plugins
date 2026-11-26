package online.yudream.base.plugin.ymcl.infrastructure.pds;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsClientTest {
    @TempDir Path temp;

    static YmclPdsConfig config() {
        return YmclPdsConfig.fromEnvironment(Map.of("YUDREAM_YMCL_PDS_DOMAIN_ID", "tenant",
                "YUDREAM_YMCL_PDS_DRIVE_ID", "2", "YUDREAM_YMCL_PDS_API_KEY", "fake-server-key"));
    }

    @Test
    void usesBearerForApisAndUploadsAllPartsWithoutForwardingKey() throws Exception {
        byte[] content = new byte[16 * 1024 * 1024 + 7];
        for (int n = 0; n < content.length; n++) content[n] = (byte) (n % 253);
        Path file = Files.write(temp.resolve("resource.jar"), content);
        String sha = hash(content, "SHA-512"), sha1 = hash(content, "SHA-1");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        List<byte[]> uploaded = new ArrayList<>();
        List<String> uploadAuth = new ArrayList<>(), apiAuth = new ArrayList<>();
        AtomicInteger complete = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/upload/")) {
                uploadAuth.add(exchange.getRequestHeaders().getFirst("Authorization"));
                uploaded.add(exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                return;
            }
            apiAuth.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Map<?, ?> body = JSON.readValue(exchange.getRequestBody(), Map.class);
            Map<String, Object> response = new LinkedHashMap<>();
            if (path.equals("/v2/file/create")) {
                if ("folder".equals(body.get("type"))) response.putAll(Map.of("file_id", "folder-1", "type", "folder", "exist", true));
                else response.putAll(Map.of("file_id", "object-1", "upload_id", "upload-1", "part_info_list", List.of(
                        Map.of("part_number", 1, "upload_url", base + "/upload/1"),
                        Map.of("part_number", 2, "upload_url", base + "/upload/2"))));
            } else if (path.equals("/v2/file/complete")) {
                complete.incrementAndGet();
                response.put("file_id", body.get("file_id"));
            } else if (path.equals("/v2/file/get")) {
                response.putAll(Map.of("type", "file", "status", "available", "size", content.length, "content_hash", sha1));
            } else if (path.equals("/v2/file/get_download_url")) {
                response.putAll(Map.of("url", base + "/signed/resource?signature=temporary",
                        "expiration", Instant.now().plusSeconds(900).toString()));
            }
            byte[] bytes = JSON.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var client = new YmclPdsClient(config(), HttpClient.newHttpClient(), URI.create(base), uri -> base.equals("http://" + uri.getAuthority()))) {
            var object = client.upload(file, sha, sha1, content.length);
            assertEquals("object-1", object.fileId());
            assertEquals(1, complete.get());
            assertEquals(2, uploaded.size());
            assertEquals(16 * 1024 * 1024, uploaded.get(0).length);
            assertEquals(7, uploaded.get(1).length);
            byte[] joined = new byte[content.length];
            System.arraycopy(uploaded.get(0), 0, joined, 0, uploaded.get(0).length);
            System.arraycopy(uploaded.get(1), 0, joined, uploaded.get(0).length, 7);
            assertArrayEquals(content, joined);
            assertTrue(client.downloadLink("object-1").url().contains("signature=temporary"));
            assertTrue(uploadAuth.stream().allMatch(java.util.Objects::isNull));
            assertTrue(apiAuth.stream().allMatch("Bearer fake-server-key"::equals));
        } finally { server.stop(0); }
    }

    @Test
    void refusesMismatchedExistingObjectAndSanitizesUpstreamErrors() throws Exception {
        byte[] content = "valid".getBytes();
        Path file = Files.write(temp.resolve("resource.jar"), content);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Map<?, ?> body = JSON.readValue(exchange.getRequestBody(), Map.class);
            Object response;
            int status = 200;
            if (path.equals("/v2/file/create")) response = "folder".equals(body.get("type"))
                    ? Map.of("file_id", "folder-1", "type", "folder") : Map.of("file_id", "existing", "exist", true);
            else if (path.equals("/v2/file/get")) response = Map.of("status", "available", "type", "file", "size", 999, "content_hash", "bad");
            else { status = 403; response = Map.of("code", "Forbidden", "message", "private-key-secret-and-signed-url"); }
            byte[] bytes = JSON.writeValueAsBytes(response);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var client = new YmclPdsClient(config(), HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), uri -> true)) {
            assertEquals("PDS.RemoteIntegrityMismatch", assertThrows(java.io.IOException.class,
                    () -> client.upload(file, hash(content, "SHA-512"), hash(content, "SHA-1"), content.length)).getMessage());
            var failure = assertThrows(java.io.IOException.class, () -> client.downloadLink("missing"));
            assertEquals("PDS.Forbidden", failure.getMessage());
            assertFalse(failure.toString().contains("private-key"));
        } finally { server.stop(0); }
    }

    @Test
    void createsClassificationHierarchyAndRejectsUnsafeFolderPaths() throws Exception {
        byte[] content = "resource".getBytes();
        String sha512 = hash(content, "SHA-512"), sha1 = hash(content, "SHA-1");
        Path file = Files.write(temp.resolve("resource"), content);
        List<String> folders = new ArrayList<>(), parents = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            Map<?, ?> body = JSON.readValue(exchange.getRequestBody(), Map.class);
            Object response;
            if (exchange.getRequestURI().getPath().equals("/v2/file/create")) {
                if ("folder".equals(body.get("type"))) {
                    folders.add(String.valueOf(body.get("name")));
                    parents.add(String.valueOf(body.get("parent_file_id")));
                    response = Map.of("file_id", "folder-" + folders.size(), "type", "folder");
                } else {
                    parents.add(String.valueOf(body.get("parent_file_id")));
                    response = Map.of("file_id", "object", "rapid_upload", true);
                }
            } else response = Map.of("type", "file", "status", "available", "size", content.length, "content_hash", sha1);
            byte[] bytes = JSON.writeValueAsBytes(response);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var client = new YmclPdsClient(config(), HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), uri -> true)) {
            String path = "resources/modrinth/mod/AABBCCDD/IIJJKKLL";
            client.upload(file, sha512, sha1, content.length, path);
            assertEquals(List.of("ymcl", "resources", "modrinth", "mod", "AABBCCDD", "IIJJKKLL"), folders);
            assertEquals(List.of("root", "folder-1", "folder-2", "folder-3", "folder-4", "folder-5", "folder-6"), parents);
            client.upload(file, sha512, sha1, content.length, path);
            assertEquals(6, folders.size(), "复用分类目录");
            assertThrows(java.io.IOException.class, () -> client.upload(file, sha512, sha1, content.length, "resources/../other"));
        } finally { server.stop(0); }
    }

    @Test
    void sourcePolicyRejectsLocalAndReservedAddressesAndUnexpectedHosts() throws Exception {
        for (String address : List.of("127.0.0.1", "10.0.0.1", "169.254.169.254", "100.100.100.200", "172.16.0.1",
                "192.168.0.1", "::1", "fd00::1", "fe80::1", "198.18.0.1")) {
            assertFalse(YmclSourceDownloader.publicAddress(InetAddress.getByName(address)), address);
        }
        assertTrue(YmclSourceDownloader.publicAddress(InetAddress.getByName("1.1.1.1")));
        try (var source = new YmclSourceDownloader(Set.of("cdn.modrinth.com"), 1024)) {
            for (String uri : List.of("http://cdn.modrinth.com/file", "https://127.0.0.1/file",
                    "https://evil.example/file", "https://user:secret@cdn.modrinth.com/file", "https://cdn.modrinth.com:8443/file")) {
                assertThrows(java.io.IOException.class, () -> source.validate(URI.create(uri)));
            }
        }
        assertFalse(config().publicView().toString().contains("fake-server-key"));
        assertFalse(YmclPdsConfig.fromEnvironment(Map.of()).enabled());
    }
}
