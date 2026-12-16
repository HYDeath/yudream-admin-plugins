package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.*;
import online.yudream.base.plugin.spi.system.security.PluginPrincipal;
import online.yudream.base.plugin.ymcl.application.service.*;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.Documents;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.FileStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** 问题 8：自研 MOD 仅登录后下载（Q1），以及可选组件阶段一缺陷 1、3。 */
class YmclPackLoginAndFeaturesTest {
    private final Documents documents = new Documents();
    private final FileStore files = new FileStore();
    private final List<Object> servers = new ArrayList<>(List.of(List.of(Map.of("serverId", "public", "testServer", false))));
    private final YmclDistributionAccess access = new YmclDistributionAccess(documents, () -> servers);
    private final YmclMipPacksController controller = new YmclMipPacksController(files, documents, new YmclEventBus(),
            () -> YmclPdsMirrorService.disabled(documents, files), access);
    private final byte[] own = "our-own-mod".getBytes(StandardCharsets.UTF_8);
    private final byte[] shaders = "shader-pack".getBytes(StandardCharsets.UTF_8);
    private final byte[] minimap = "minimap-mod".getBytes(StandardCharsets.UTF_8);
    private final PluginPrincipal player = new PluginPrincipal(7L, List.of());

    // ---- 登录后下载 ----

    @Test
    void anonymousRequestsForPublicPackContentAreAskedToLogIn() throws Exception {
        publish("pack", "1", null);
        String sha = hash(own, "SHA-512");
        assertEquals(200, controller.versions(get("/mip/api/packs/pack/versions", null)).status(), "版本列表仍公开");
        for (var response : List.of(
                controller.manifest(get("/mip/api/packs/pack/manifest/1", null)),
                controller.packMrpack(get("/mip/api/packs/pack/versions/1/mrpack", null)),
                controller.object(get("/mip/objects/" + sha, null)),
                controller.objectHead(get("/mip/objects/" + sha, null)))) {
            assertEquals(401, response.status());
            assertEquals("login_required", JSON.valueToTree(response.body()).get("error").asText());
        }
        assertEquals(404, controller.object(get("/mip/objects/" + "0".repeat(128), null)).status(), "未引用对象仍按不存在处理");
    }

    @Test
    void signedInPlayerGetsReusableTicketsThatOldLaunchersFollow() throws Exception {
        publish("pack", "1", null);
        String sha = hash(own, "SHA-512");
        var manifest = controller.manifest(get("/mip/api/packs/pack/manifest/1", player));
        assertEquals(200, manifest.status());
        String url = casUrl(manifest, "mods/own.jar");
        assertTrue(url.endsWith("/mip/objects/" + sha + url.substring(url.indexOf("?ticket="))), url);
        String ticket = url.substring(url.indexOf("?ticket=") + 8);
        // 启动器的下载器不带会话：只凭票据下载
        var byTicket = controller.object(new PluginHttpRequest("GET", "/mip/objects/" + sha, Map.of(),
                Map.of("ticket", List.of(ticket)), "", null));
        assertEquals(200, byTicket.status());
        assertArrayEquals(own, (byte[]) byTicket.body());
        assertEquals("private, no-store", byTicket.headers().get("Cache-Control"));
        assertEquals(200, controller.object(get("/mip/objects/" + sha, player)).status(), "带会话直接下载");
        // 反复检查更新复用同一张票据
        assertEquals(url, casUrl(controller.manifest(get("/mip/api/packs/pack/manifest/1", player)), "mods/own.jar"));
        assertNotEquals(ticket, access.objectTicket("pack", "1", new PluginPrincipal(8L, List.of())));
        // mrpack 合成：overrides 原样携带，玩家已登录
        var mrpack = controller.packMrpack(get("/mip/api/packs/pack/versions/1/mrpack", player));
        assertEquals(200, mrpack.status());
        assertArrayEquals(own, unzip((byte[]) mrpack.body()).get("overrides/mods/own.jar"));
    }

    @Test
    void reusedTicketsAlwaysLeaveTenMinutesForQueuedDownloads() throws Exception {
        publish("pack", "1", null);
        var time = new java.util.concurrent.atomic.AtomicLong(1_000L);
        var clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(time.get()); }
        };
        var timed = new YmclDistributionAccess(documents, () -> servers, clock);
        String first = timed.objectTicket("pack", "1", player);
        time.addAndGet(5 * 60_000);
        assertEquals(first, timed.objectTicket("pack", "1", player), "还剩 10 分钟：复用");
        time.addAndGet(60_000);
        String second = timed.objectTicket("pack", "1", player);
        assertNotEquals(first, second, "不足 10 分钟：换新票据");
        assertTrue(timed.ticketAllows(first, hash(own, "SHA-512")), "旧票据到期前仍可用");
    }

    @Test
    void domainCanReopenAnonymousDownloads() throws Exception {
        documents.save("ymcl_config", "domain", Map.of(YmclDistributionAccess.LOGIN_REQUIRED_KEY, false));
        publish("pack", "1", null);
        String sha = hash(own, "SHA-512");
        var manifest = controller.manifest(get("/mip/api/packs/pack/manifest/1", null));
        assertEquals(200, manifest.status());
        assertFalse(casUrl(manifest, "mods/own.jar").contains("ticket="));
        assertEquals(200, controller.object(get("/mip/objects/" + sha, null)).status());
        assertNull(access.objectTicket("pack", "1", player));
    }

    @Test
    void mirroredThirdPartyFilesStayAnonymous() throws Exception {
        byte[] installer = "loader-installer".getBytes(StandardCharsets.UTF_8);
        String sha = hash(installer, "SHA-512");
        var parts = new LinkedHashMap<String, PluginHttpPart>();
        parts.put("url", new PluginHttpPart("url", null, "text/plain", "https://example.com/installer.jar".getBytes()));
        parts.put("sha512", new PluginHttpPart("sha512", null, "text/plain", sha.getBytes()));
        parts.put("file", new PluginHttpPart("file", "installer.jar", "application/java-archive", installer));
        assertEquals(200, controller.putMirror(new PluginHttpRequest("POST", "/mip/api/mirrors", Map.of(), Map.of(), "", parts, principal())).status());
        assertEquals(200, controller.object(get("/mip/objects/" + sha, null)).status());
    }

    // ---- 可选组件：mrpack 安装集（缺陷 1、3）----

    @Test
    void explicitFeatureSelectionIsAuthoritativeAndOmittedSelectionUsesDefaults() throws Exception {
        publishWithFeatures(false);
        assertEquals(Set.of("mods/own.jar", "shaderpacks/a.zip"), overrides(null));
        assertEquals(Set.of("mods/own.jar"), overrides(""), "空勾选 = 关闭默认组件");
        assertEquals(Set.of("mods/own.jar", "mods/minimap.jar"), overrides("minimap"), "选互斥项不再连带默认项");
        var clash = controller.packMrpack(mrpack("shaders,minimap"));
        assertEquals(400, clash.status());
        assertEquals("feature_conflict", JSON.valueToTree(clash.body()).get("error").asText());
        assertEquals(400, controller.packMrpack(mrpack("nope")).status());
    }

    @Test
    void publishingTwoConflictingDefaultsIsRejected() throws Exception {
        var response = ingest(packArchive(true), "1");
        assertEquals(400, response.status());
        assertTrue(JSON.writeValueAsString(response.body()).contains("conflict"), String.valueOf(response.body()));
    }

    private Set<String> overrides(String features) throws Exception {
        var response = controller.packMrpack(mrpack(features));
        assertEquals(200, response.status(), String.valueOf(response.body()));
        Set<String> result = new TreeSet<>();
        for (String name : unzip((byte[]) response.body()).keySet()) {
            if (name.startsWith("overrides/")) result.add(name.substring("overrides/".length()));
        }
        return result;
    }

    private PluginHttpRequest mrpack(String features) {
        Map<String, List<String>> query = features == null ? Map.of() : Map.of("features", List.of(features));
        return new PluginHttpRequest("GET", "/mip/api/packs/opt/versions/1/mrpack", Map.of(), query, "", player);
    }

    private void publishWithFeatures(boolean minimapDefault) throws Exception {
        var response = ingest(packArchive(minimapDefault), "1");
        assertEquals(200, response.status(), String.valueOf(response.body()));
    }

    private byte[] packArchive(boolean minimapDefault) throws Exception {
        var mip = Map.of("features", List.of(
                Map.of("id", "shaders", "name", "光影", "default", true, "conflicts", List.of("minimap"), "files", List.of("shaderpacks/*")),
                Map.of("id", "minimap", "name", "小地图", "default", minimapDefault, "files", List.of("mods/minimap.jar"))));
        return zip(Map.of("modrinth.index.json", index("opt", "1"), "mip.json", JSON.writeValueAsBytes(mip),
                "overrides/mods/own.jar", own, "overrides/shaderpacks/a.zip", shaders, "overrides/mods/minimap.jar", minimap));
    }

    private PluginHttpResponse ingest(byte[] archive, String version) {
        var parts = new LinkedHashMap<String, PluginHttpPart>();
        parts.put("file", new PluginHttpPart("file", "client.mrpack", "application/zip", archive));
        parts.put("version", new PluginHttpPart("version", null, "text/plain", version.getBytes()));
        return controller.ingest(new PluginHttpRequest("POST", "/mip/api/packs/opt/ingest", Map.of(), Map.of(), "", parts, principal("*")));
    }

    private void publish(String pack, String version, String server) throws Exception {
        byte[] archive = zip(Map.of("modrinth.index.json", index(pack, version), "overrides/mods/own.jar", own));
        var parts = new LinkedHashMap<String, PluginHttpPart>();
        parts.put("file", new PluginHttpPart("file", "client.mrpack", "application/zip", archive));
        parts.put("version", new PluginHttpPart("version", null, "text/plain", version.getBytes()));
        if (server != null) parts.put("bind", new PluginHttpPart("bind", null, "application/json", JSON.writeValueAsBytes(Map.of("serverId", server))));
        assertEquals(200, controller.ingest(new PluginHttpRequest("POST", "/mip/api/packs/" + pack + "/ingest", Map.of(), Map.of(), "", parts, principal("*"))).status());
    }

    private static byte[] index(String pack, String version) throws Exception {
        return JSON.writeValueAsBytes(Map.of("formatVersion", 1, "game", "minecraft", "name", pack, "versionId", version,
                "dependencies", Map.of("minecraft", "26.3", "fabric-loader", "0.19.5"), "files", List.of()));
    }

    private static String casUrl(PluginHttpResponse manifest, String path) {
        for (var file : JSON.valueToTree(manifest.body()).get("files")) {
            if (path.equals(file.get("path").asText())) return file.get("sources").get(0).get("url").asText();
        }
        throw new AssertionError("no " + path);
    }

    private static PluginPrincipal principal(String... permissions) { return new PluginPrincipal(1L, List.of(permissions)); }
    private static PluginHttpRequest get(String path, PluginPrincipal principal) { return new PluginHttpRequest("GET", path, Map.of(), Map.of(), "", principal); }
}
