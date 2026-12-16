package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.ymcl.application.service.*;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.Documents;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.FileStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclDistributionSecurityTest {
    private final Documents documents = new Documents();
    private final FileStore files = new FileStore();
    private final List<Object> servers = new ArrayList<>(List.of(List.of(
            Map.of("serverId", "public", "testServer", false), Map.of("serverId", "test", "testServer", true))));
    private final YmclDistributionAccess access = new YmclDistributionAccess(documents, () -> servers);
    private final YmclEventBus events = new YmclEventBus();
    private final YmclMipPacksController controller = new YmclMipPacksController(files, documents, events,
            () -> YmclPdsMirrorService.disabled(documents, files), access);
    private final byte[] secret = "private-client-data".getBytes(StandardCharsets.UTF_8);

    @Test
    void adminBundleListAndFilePreviewRequirePublisherPermission() throws ReflectiveOperationException {
        for (var method : List.of(
                YmclBundlesController.class.getMethod("listBundles", PluginHttpRequest.class),
                YmclMipPacksController.class.getMethod("previewObject", PluginHttpRequest.class))) {
            assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION, method.getAnnotation(PluginHttpEndpoint.class).permission());
        }
    }

    @Test
    void protectsVersionsArchivesManifestsObjectsHeadRangesAndScopedDownloadGrants() throws Exception {
        publish("private", "1", "test");
        String sha = hash(secret, "SHA-512");
        String version = "/mip/api/packs/private/versions";
        String manifest = "/mip/api/packs/private/manifest/1";
        String archive = version + "/1/mrpack";
        String object = "/mip/objects/" + sha;
        var view = principal(YmclDistributionAccess.TEST_VIEW);
        var download = principal(YmclDistributionAccess.TEST_DOWNLOAD);
        var both = principal(YmclDistributionAccess.TEST_VIEW, YmclDistributionAccess.TEST_DOWNLOAD);
        for (PluginPrincipal denied : Arrays.asList(null, principal("plugin:minecraft-server:manage"), download)) {
            assertEquals(404, controller.versions(request(version, denied)).status());
            assertEquals(404, controller.packMrpack(request(archive, denied)).status());
            assertEquals(404, controller.manifest(request(manifest, denied)).status());
            assertEquals(404, controller.object(request(object, denied)).status());
            assertEquals(404, controller.objectHead(request(object, denied)).status());
        }
        assertEquals(200, controller.versions(request(version, view)).status());
        assertEquals(404, controller.manifest(request(manifest, view)).status());
        assertEquals(404, controller.packMrpack(request(archive, view)).status());
        assertEquals(200, controller.packMrpack(request(archive, both)).status());
        var range = controller.object(new PluginHttpRequest("GET", object, Map.of("Range", List.of("bytes=2-5")), Map.of(), "", both));
        assertEquals(206, range.status());
        assertEquals("private, no-store", range.headers().get("Cache-Control"));
        assertFalse(range.headers().containsKey("Location"));
        assertArrayEquals(Arrays.copyOfRange(secret, 2, 6), (byte[]) range.body());
        var downloadedManifest = controller.manifest(request(manifest, both));
        var source = JSON.valueToTree(downloadedManifest.body()).get("files").get(0).get("sources").get(0).get("url").asText();
        String ticket = source.substring(source.indexOf("?ticket=") + 8);
        assertEquals(43, ticket.length());
        var ticketRequest = new PluginHttpRequest("GET", object, Map.of(), Map.of("ticket", List.of(ticket)), "", null);
        assertArrayEquals(secret, (byte[]) controller.object(ticketRequest).body());
        assertFalse(access.ticketAllows(ticket, "0".repeat(128)));
        assertFalse(access.ticketAllows(ticket.substring(1) + "!", sha));
        documents.delete("ymcl_pack_versions", "private@1");
        assertFalse(access.ticketAllows(ticket, sha));
    }

    @Test
    void seasonBindingsRestrictArchivedTestPacksAndGrantsExpire() throws Exception {
        publish("season-pack", "1", null);
        servers.add(Map.of("serverId", "archived", "enabled", false, "testServer", true, "packIds", List.of("season-pack")));
        assertFalse(access.packVisible("season-pack", null));
        assertThrows(IllegalArgumentException.class, () -> access.validateBinding("public", List.of("season-pack")));
        var time = new java.util.concurrent.atomic.AtomicLong(1000L);
        var clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(time.get()); }
        };
        var timed = new YmclDistributionAccess(documents, () -> servers, clock);
        String ticket = timed.objectTicket("season-pack", "1", principal("*"));
        String sha = hash(secret, "SHA-512");
        assertTrue(timed.ticketAllows(ticket, sha));
        time.set(901000L);
        assertFalse(timed.ticketAllows(ticket, sha));
        servers.clear();
        assertTrue(new YmclDistributionAccess(documents).packRestricted("season-pack"));
    }

    @Test
    void restrictionsSurviveUnbindingServerDeletionAndCannotBeBoundToPublicServer() throws Exception {
        publish("private", "1", "test");
        assertThrows(IllegalArgumentException.class, () -> access.validateBinding("public", List.of("private")));
        documents.delete("ymcl_bindings", "test");
        servers.clear();
        assertTrue(access.packRestricted("private"));
        assertFalse(access.packVisible("private", null));
        assertFalse(access.eventVisible(Map.of("payload", Map.of("packId", "private")), null));
        assertFalse(access.objectPublic(hash(secret, "SHA-512")));
        assertEquals(404, controller.object(request("/mip/objects/" + "0".repeat(128), principal("*"))).status());
    }

    @Test
    void publicReferencesAllowSharedObjectsButAnUnreferencedStagingObjectIsNeverPublic() throws Exception {
        publish("private", "1", "test");
        String sha = hash(secret, "SHA-512");
        assertEquals(404, controller.object(request("/mip/objects/" + sha, null)).status());
        publish("public-pack", "1", "public");
        assertEquals(401, controller.object(request("/mip/objects/" + sha, null)).status(), "公开包的自研文件需登录");
        assertEquals(200, controller.object(request("/mip/objects/" + sha, new PluginPrincipal(9L, List.of()))).status());
        assertFalse(access.packVisible("private", null), "摘要共享不放开测试包元数据");
        assertThrows(IllegalArgumentException.class, () -> access.validateBinding("test", List.of("public-pack")));
    }

    @Test
    void liveAndReplayEventsDoNotRevealPrivatePackIds() throws Exception {
        publish("private", "1", "test");
        var response = new YmclEventsController(events, access).events(request("/v1/events", null));
        var stream = (PluginSseStream) response.body();
        List<Object> delivered = new ArrayList<>();
        var subscriber = new PluginSseStream.Subscriber() {
            public void send(String type, Object value) { delivered.add(value); }
            public void complete() {}
            public void error(Throwable error) { fail(error); }
        };
        stream.subscribe(subscriber);
        events.publish(YmclEventBus.TYPE_PACK_UPDATED, Map.of("packId", "private"));
        events.publish(YmclEventBus.TYPE_PACK_UPDATED, Map.of("packId", "public-pack"));
        stream.unsubscribe(subscriber);
        assertFalse(JSON.writeValueAsString(delivered).contains("private"));
        assertTrue(JSON.writeValueAsString(delivered).contains("public-pack"));
    }

    @Test
    void independentServersKeepPinnedAndLatestReleasesAcrossPublications() throws Exception {
        servers.add(Map.of("serverId", "second", "testServer", false));
        publish("alpha", "1", "public");
        publish("beta", "1", "second");
        var bindings = new YmclMipController(null, documents, events, null, access);
        String path = "/mip/api/servers/public/binding";
        var pinned = Map.of("packId", "alpha", "channel", "stable", "pinnedVersion", "1", "updatePolicy", "launch-only");
        assertEquals(200, bindings.putBinding(new PluginHttpRequest("PUT", path, Map.of(), Map.of(),
                JSON.writeValueAsString(pinned), principal("*"))).status());
        publish("alpha", "2", "public");
        publish("beta", "3", "second");
        var first = documents.findById("ymcl_bindings", "public").orElseThrow();
        var second = documents.findById("ymcl_bindings", "second").orElseThrow();
        assertEquals("launch-only", first.get("updatePolicy"));
        assertEquals("1", access.releaseFor(first).orElseThrow().get("version"));
        assertEquals("3", access.releaseFor(second).orElseThrow().get("version"));
        assertEquals("2", access.releaseFor(Map.of("packId", "alpha")).orElseThrow().get("version"));
        for (var invalid : List.of(Map.of("packId", "beta"), Map.of("packId", "alpha", "channel", "beta"),
                Map.of("packId", "alpha", "pinnedVersion", "9"))) {
            assertEquals(400, bindings.putBinding(new PluginHttpRequest("PUT", path, Map.of(), Map.of(),
                    JSON.writeValueAsString(invalid), principal("*"))).status());
        }
        assertEquals(first, documents.findById("ymcl_bindings", "public").orElseThrow());
        assertEquals(second, documents.findById("ymcl_bindings", "second").orElseThrow());
    }

    private void publish(String pack, String version, String server) throws Exception {
        byte[] archive = zip(Map.of("modrinth.index.json", JSON.writeValueAsBytes(Map.of("formatVersion", 1, "game", "minecraft", "name", pack,
                        "versionId", version, "dependencies", Map.of("minecraft", "26.3", "fabric-loader", "0.19.5"), "files", List.of())),
                "overrides/config/private.txt", secret));
        var parts = new LinkedHashMap<String, PluginHttpPart>();
        parts.put("file", new PluginHttpPart("file", "client.mrpack", "application/zip", archive));
        parts.put("version", new PluginHttpPart("version", null, "text/plain", version.getBytes()));
        if (server != null) parts.put("bind", new PluginHttpPart("bind", null, "application/json", JSON.writeValueAsBytes(Map.of("serverId", server))));
        assertEquals(200, controller.ingest(new PluginHttpRequest("POST", "/mip/api/packs/" + pack + "/ingest", Map.of(), Map.of(), "", parts, principal("*"))).status());
    }

    private static PluginPrincipal principal(String... permissions) { return new PluginPrincipal(1L, List.of(permissions)); }
    private static PluginHttpRequest request(String path, PluginPrincipal principal) { return new PluginHttpRequest("GET", path, Map.of(), Map.of(), "", principal); }
}
