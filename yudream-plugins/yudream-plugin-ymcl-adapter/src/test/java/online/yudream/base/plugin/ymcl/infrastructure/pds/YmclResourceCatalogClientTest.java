package online.yudream.base.plugin.ymcl.infrastructure.pds;

import com.sun.net.httpserver.HttpServer;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.JSON;
import static org.junit.jupiter.api.Assertions.*;

class YmclResourceCatalogClientTest {
    @Test
    void resolvesOfficialFilesAndClassificationWithCredentialIsolation() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> mrKeys = new ArrayList<>(), cfKeys = new ArrayList<>();
        AtomicBoolean denied = new AtomicBoolean();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            (path.startsWith("/v2/") ? mrKeys : cfKeys).add(exchange.getRequestHeaders().getFirst("x-api-key"));
            Object body = switch (path) {
                case "/v2/project/AABBCCDD/version/IIJJKKLL", "/v2/project/AABBCCDD/version/1.0.0+fabric" -> {
                    String versionPath = path.substring(path.lastIndexOf('/') + 1);
                    yield Map.of("id", "IIJJKKLL", "project_id", "AABBCCDD", "version_number", "1.0.0+fabric", "loaders", List.of("fabric"),
                            "game_versions", List.of("1.21.1"), "files", List.of(Map.of("filename", "mod+test.jar", "size", 123,
                                    "url", "https://cdn-alt.modrinth.com/data/AABBCCDD/versions/" + versionPath + "/mod%2Btest.jar",
                                    "hashes", Map.of("sha512", "a".repeat(128), "sha1", "b".repeat(40)))));
                }
                case "/v2/project/AABBCCDD" -> Map.of("id", "AABBCCDD", "title", "MR Demo", "project_type", "mod",
                        "categories", List.of("technology"), "additional_categories", List.of("utility"));
                case "/v1/mods/files" -> {
                    var request = JSON.readTree(exchange.getRequestBody());
                    if (!exchange.getRequestMethod().equals("POST") || request.path("fileIds").get(0).asLong() != 1234567L) {
                        throw new IOException("bad_fixture_request");
                    }
                    yield Map.of("data", List.of(Map.of("id", 1234567, "modId", 42, "gameId", 432,
                            "fileName", "mod.jar", "isAvailable", true, "fileLength", 123,
                            "downloadUrl", "https://edge.forgecdn.net/files/1234/567/mod.jar",
                            "hashes", List.of(Map.of("algo", 1, "value", "c".repeat(40))), "gameVersions", List.of("1.21.1", "NeoForge"))));
                }
                case "/v1/mods/42" -> Map.of("data", Map.of("id", 42, "gameId", 432, "name", "CF Demo", "classId", 6,
                        "allowModDistribution", !denied.get(), "categories", List.of(Map.of("slug", "technology"))));
                default -> Map.of();
            };
            byte[] bytes = JSON.writeValueAsBytes(body);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        try (var catalog = new YmclResourceCatalogClient(HttpClient.newHttpClient(), base, base, "fake-cf-key")) {
            var mr = catalog.resolve(YmclResourceRequest.modrinth("AABBCCDD", "IIJJKKLL", "mod+test.jar"));
            assertEquals("mod", mr.type());
            assertEquals(List.of("technology", "utility"), mr.categories());
            assertEquals("a".repeat(128), mr.sha512());
            assertEquals("MR Demo", mr.title());
            assertEquals("IIJJKKLL", catalog.resolve(YmclResourceRequest.modrinth("AABBCCDD", "1.0.0+fabric", "mod+test.jar")).versionId());
            var cf = YmclResourceRequest.curseforge("1234", "567", "mod.jar");
            var metadata = catalog.resolve(cf);
            assertEquals("42", metadata.projectId());
            assertNull(metadata.sha512());
            assertEquals("c".repeat(40), metadata.sha1());
            assertEquals(List.of("neoforge"), metadata.loaders());
            assertEquals(List.of("https://mediafilez.forgecdn.net/files/1234/567/mod.jar",
                    "https://edge.forgecdn.net/files/1234/567/mod.jar"), metadata.sources());
            denied.set(true);
            assertEquals("resource_distribution_disabled", assertThrows(IOException.class, () -> catalog.resolve(cf)).getMessage());
            assertEquals("resource_file_not_found", assertThrows(IOException.class,
                    () -> catalog.resolve(YmclResourceRequest.modrinth("AABBCCDD", "IIJJKKLL", "fake.jar"))).getMessage());
            assertTrue(mrKeys.stream().allMatch(java.util.Objects::isNull));
            assertTrue(cfKeys.stream().allMatch("fake-cf-key"::equals));
        } finally { server.stop(0); }
    }

    @Test
    void rejectsPathTraversalAndUntrustedSourcesAndDoesNotExposeKeys() {
        for (String path : List.of("/v1/proxy/data/A/V/../../mod.jar", "/v1/proxy/data/A/versions/V/%2e%2e",
                "/v1/proxy/data/A/versions/V/evil%2fmod.jar", "/v1/proxy/data/A/versions/V/%252e%252e",
                "/v1/proxy/files/1/1000/file.jar", "/v1/proxy/files/01/1/file.jar")) {
            assertThrows(IllegalArgumentException.class, () -> YmclResourceRequest.fromPluginPath(path), path);
        }
        var request = YmclResourceRequest.modrinth("AABBCCDD", "IIJJKKLL", "mod+test.jar");
        assertEquals(request.id(), YmclResourceRequest.fromPluginPath("/v1/proxy/data/AABBCCDD/versions/IIJJKKLL/mod%2Btest.jar").id());
        assertTrue(request.sourceUrl().endsWith("mod+test.jar"));
        var cf = YmclResourceRequest.curseforge("1234", "7", "mod.jar");
        assertEquals("1234007", cf.versionId());
        assertEquals(cf.id(), YmclResourceRequest.curseforge("1234", "007", "mod.jar").id());
        assertEquals("https://mediafilez.forgecdn.net/files/1234/7/mod.jar", cf.sourceUrl());
        assertTrue(YmclResourceCatalogClient.matchesSource(cf, "https://edge.forgecdn.net/files/1234/7/mod.jar"));
        for (String source : List.of("https://evil.example/data/AABBCCDD/versions/IIJJKKLL/mod+test.jar",
                "https://cdn.modrinth.com/data/AABBCCDD/versions/OTHER/mod+test.jar",
                request.sourceUrl() + "?key=secret", "http://cdn.modrinth.com/data/AABBCCDD/versions/IIJJKKLL/mod+test.jar")) {
            assertFalse(YmclResourceCatalogClient.matchesSource(request, source));
        }
        var config = YmclResourceProxyConfig.fromEnvironment(Map.of("YUDREAM_YMCL_CURSEFORGE_API_KEY", "fake-cf-key"));
        assertFalse(config.publicView().toString().contains("fake-cf-key"));
        assertEquals("token", config.auth());
        assertThrows(IllegalArgumentException.class, () -> YmclResourceProxyConfig.fromEnvironment(Map.of("YUDREAM_YMCL_PROXY_AUTH", "anything")));
    }
}
