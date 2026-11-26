package online.yudream.base.plugin.ymcl.application.service;

import com.fasterxml.jackson.core.type.TypeReference;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.ymcl.application.dto.YmclPdsSettingsUpdate;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclPdsAdminController;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclResourceProxyController;
import online.yudream.base.plugin.ymcl.interfaces.support.YmclObjectDownloads;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclPdsSettingsServiceTest {
    private static final String PDS_KEY = "test-pds-private";
    private static final String CF_KEY = "$test$cf-private";
    private static final class Secrets implements PluginSecretStore {
        private final Map<String, byte[]> data = new LinkedHashMap<>();
        boolean fail;
        public void put(String key, byte[] value) {
            if (fail) throw new IllegalStateException("storage unavailable");
            data.put(key, value.clone());
        }
        public Optional<byte[]> get(String key) { return Optional.ofNullable(data.get(key)).map(byte[]::clone); }
        public boolean delete(String key) { return data.remove(key) != null; }
        Map<String, String> settings() throws Exception {
            return JSON.readValue(data.values().iterator().next(), new TypeReference<>() {});
        }
    }

    private YmclPdsSettingsUpdate update(String body) throws Exception {
        return JSON.readValue(body, YmclPdsSettingsUpdate.class);
    }

    private YmclPdsSettingsUpdate configured() throws Exception {
        return update("""
                {"enabled":true,"domainId":"tenant-test","driveId":"2","parentFileId":"root",
                 "folderName":"ymcl","publicOrigin":"https://admin.example.com/host/",
                 "apiKey":"test-pds-private","additionalSourceHosts":["downloads.example.com"],
                 "proxy":{"enabled":true,"auth":"public","maxPending":32,"curseforgeApiKey":"$test$cf-private"}}
                """);
    }

    private PluginHttpRequest request(String method, String path, String body) {
        return new PluginHttpRequest(method, path, Map.of(), Map.of(), body, Map.of(), null);
    }

    @Test
    void savesWithoutEnvironmentAndRestoresWithMaskedCredentialsAndSameTarget() throws Exception {
        var secrets = new Secrets();
        var docs = new Documents();
        var files = new FileStore();
        String target;
        try (var service = new YmclPdsSettingsService(secrets, docs, files, Map.of())) {
            assertFalse(service.current().mirrors().enabled());
            var view = service.save(configured());
            assertEquals(true, view.get("enabled"));
            assertEquals(true, view.get("credentialConfigured"));
            assertEquals("https://admin.example.com/host", view.get("publicOrigin"));
            assertEquals(List.of("downloads.example.com"), view.get("additionalSourceHosts"));
            assertFalse(JSON.writeValueAsString(view).contains(PDS_KEY));
            assertFalse(JSON.writeValueAsString(view).contains(CF_KEY));
            assertFalse(configured().toString().contains(PDS_KEY));
            assertFalse(configured().proxy().toString().contains(CF_KEY));
            assertEquals(1, secrets.data.size());
            assertEquals(PDS_KEY, secrets.settings().get("YUDREAM_YMCL_PDS_API_KEY"));
            assertEquals(CF_KEY, secrets.settings().get("YUDREAM_YMCL_CURSEFORGE_API_KEY"));
            assertEquals(0, docs.count("ymcl_pds_settings"));
            target = String.valueOf(view.get("targetId"));
            String sha = "a".repeat(128);
            docs.save("ymcl_pds_objects", target + ":" + sha,
                    Map.of("sha512", sha, "target", target, "status", "ready", "size", 12, "fileId", "ready-file"));
            var first = service.current();
            service.save(update("{\"apiKey\":\"\",\"proxy\":{\"curseforgeApiKey\":\"\",\"auth\":\"token\"}}"));
            assertFalse(first.mirrors().enabled());
            assertFalse(first.resources().enabled());
            assertTrue(service.current().mirrors().ready(sha).isPresent());
            assertEquals(PDS_KEY, secrets.settings().get("YUDREAM_YMCL_PDS_API_KEY"));
            assertEquals(CF_KEY, secrets.settings().get("YUDREAM_YMCL_CURSEFORGE_API_KEY"));
        }
        try (var restored = new YmclPdsSettingsService(secrets, docs, files,
                Map.of("YUDREAM_YMCL_PDS_DOMAIN_ID", "environment-must-not-override"))) {
            var view = restored.current().publicView();
            assertEquals("tenant-test", view.get("domainId"));
            assertEquals(target, view.get("targetId"));
            assertEquals("token", restored.current().auth());
        }
    }

    @Test
    void legacyEnvironmentPrefillsOnceAndCannotRestoreClearedCredentialsAfterSave() throws Exception {
        var secrets = new Secrets();
        var environment = Map.of("YUDREAM_YMCL_PDS_DOMAIN_ID", "legacy", "YUDREAM_YMCL_PDS_DRIVE_ID", "2",
                "YUDREAM_YMCL_PDS_API_KEY", PDS_KEY, "YUDREAM_YMCL_CURSEFORGE_API_KEY", CF_KEY,
                "YUDREAM_YMCL_PDS_PUBLIC_ORIGIN", "https://admin.example.com");
        try (var service = new YmclPdsSettingsService(secrets, new Documents(), new FileStore(), environment)) {
            assertTrue(service.current().mirrors().enabled());
            assertTrue(secrets.data.isEmpty());
            var view = service.current().publicView();
            assertEquals("legacy", view.get("domainId"));
            assertEquals(true, view.get("credentialConfigured"));
            assertFalse(JSON.writeValueAsString(view).contains(PDS_KEY));
            service.save(update("{\"enabled\":false,\"clearApiKey\":true,\"proxy\":{\"clearCurseforgeApiKey\":true}}"));
        }
        try (var restored = new YmclPdsSettingsService(secrets, new Documents(), new FileStore(), environment)) {
            assertFalse(restored.current().mirrors().enabled());
            assertEquals(false, restored.current().publicView().get("credentialConfigured"));
            assertEquals(false, ((Map<?, ?>) restored.current().publicView().get("proxy")).get("curseforgeCredentialConfigured"));
        }
    }

    @Test
    void invalidSaveOrSecretStoreFailureKeepsCurrentRuntimeAndDurableSettings() throws Exception {
        var secrets = new Secrets();
        try (var service = new YmclPdsSettingsService(secrets, new Documents(), new FileStore(), Map.of())) {
            service.save(configured());
            var before = service.current();
            var durable = secrets.settings();
            for (String invalid : List.of(
                    "{\"domainId\":\"invalid.domain\"}",
                    "{\"maxObjectBytes\":8589934593}",
                    "{\"publicOrigin\":\"http://private.local\"}",
                    "{\"publicOrigin\":\"\"}",
                    "{\"additionalSourceHosts\":[\"*.example.com\"]}",
                    "{\"proxy\":{\"maxPending\":0}}",
                    "{\"proxy\":{\"auth\":\"static\"}}",
                    "{\"clearApiKey\":true}",
                    "{\"apiKey\":\"replacement\",\"clearApiKey\":true}")) {
                assertThrows(IllegalArgumentException.class, () -> service.save(update(invalid)));
                assertSame(before, service.current());
                assertEquals(durable, secrets.settings());
            }
            secrets.fail = true;
            assertThrows(IllegalStateException.class, () -> service.save(update("{\"apiKey\":\"replacement\"}")));
            assertSame(before, service.current());
            assertTrue(before.mirrors().enabled());
            assertEquals(durable, secrets.settings());
        }
    }

    @Test
    void existingControllersObserveHotEnableDisableAuthAndTargetChanges() throws Exception {
        var secrets = new Secrets();
        var docs = new Documents();
        var files = new FileStore();
        try (var service = new YmclPdsSettingsService(secrets, docs, files, Map.of())) {
            var admin = new YmclPdsAdminController(service);
            var tokens = new YmclDownloadTokenService(new YmclDownloadSourceService(docs));
            var proxy = new YmclResourceProxyController(service, tokens);
            var downloads = new YmclObjectDownloads(files, () -> service.current().mirrors());
            String proxyPath = "/v1/proxy/data/AABBCCDD/versions/IIJJKKLL/test.jar";
            assertEquals(401, proxy.modrinth(request("GET", proxyPath, "")).status());
            service.save(configured());
            assertEquals(302, proxy.modrinth(request("GET", proxyPath, "")).status());
            var config = admin.config(request("GET", "/v1/admin/pds/config", ""));
            assertFalse(JSON.writeValueAsString(config.body()).contains(PDS_KEY));
            String sha = "b".repeat(128);
            String target = String.valueOf(service.current().publicView().get("targetId"));
            docs.save("ymcl_pds_objects", target + ":" + sha,
                    Map.of("sha512", sha, "target", target, "status", "ready", "size", 7, "fileId", "cached"));
            var head = request("HEAD", "/mip/objects/" + sha, "");
            assertEquals(200, downloads.respond(head, sha, true).status());
            service.save(update("{\"proxy\":{\"auth\":\"token\"}}"));
            assertEquals(401, proxy.modrinth(request("GET", proxyPath, "")).status());
            service.save(update("{\"driveId\":\"3\"}"));
            assertNotEquals(target, service.current().publicView().get("targetId"));
            assertEquals(404, downloads.respond(head, sha, true).status());
            service.save(update("{\"enabled\":false,\"clearApiKey\":true,\"proxy\":{\"clearCurseforgeApiKey\":true}}"));
            assertFalse(service.current().mirrors().enabled());
            assertEquals(false, service.current().publicView().get("credentialConfigured"));
            assertFalse(secrets.settings().containsKey("YUDREAM_YMCL_CURSEFORGE_API_KEY"));
        }
    }

    @Test
    void pausedTargetKeepsCachedSummaryAndRequestCountersAcrossHotReload() throws Exception {
        var secrets = new Secrets();
        var docs = new Documents();
        try (var service = new YmclPdsSettingsService(secrets, docs, new FileStore(), Map.of())) {
            service.save(configured());
            String target = String.valueOf(service.current().publicView().get("targetId"));
            docs.save("ymcl_pds_objects", target + ":cached", Map.of("target", target, "status", "ready", "size", 19));
            service.current().mirrors().recordDownload(true);
            service.save(update("{\"enabled\":false}"));
            assertFalse(service.current().mirrors().enabled());
            assertEquals(19L, service.current().mirrors().cacheSummary().get("readyBytes"));
            assertEquals(1L, service.current().mirrors().downloadSummary().get("hits"));
            service.save(update("{\"driveId\":\"3\"}"));
            assertEquals(0L, service.current().mirrors().cacheSummary().get("total"));
            assertEquals(0L, service.current().mirrors().downloadSummary().get("requests"));
            service.save(update("{\"driveId\":\"2\"}"));
            assertEquals(19L, service.current().mirrors().cacheSummary().get("readyBytes"));
            assertEquals(1L, service.current().mirrors().downloadSummary().get("hits"));
        }
        try (var restored = new YmclPdsSettingsService(secrets, docs, new FileStore(), Map.of())) {
            assertEquals(1L, restored.current().mirrors().downloadSummary().get("hits"));
        }
    }

    @Test
    void managementWriteIsPermissionProtectedAndNeverEchoesInvalidCredentialInput() throws Exception {
        var annotation = YmclPdsAdminController.class.getMethod("saveConfig", PluginHttpRequest.class)
                .getAnnotation(PluginHttpEndpoint.class);
        assertEquals("PUT", annotation.method());
        assertEquals(YmclAdapterPlugin.PUBLISH_PERMISSION, annotation.permission());
        var secrets = new Secrets();
        try (var service = new YmclPdsSettingsService(secrets, new Documents(), new FileStore(), Map.of())) {
            var admin = new YmclPdsAdminController(service);
            for (String body : List.of("null", "[]", "{\"apiKey\":{\"private\":\"test-pds-private\"}}",
                    "{\"apiKey\":\"test-pds-private\",\"maxObjectBytes\":1.5}")) {
                var result = admin.saveConfig(request("PUT", "/v1/admin/pds/config", body));
                assertEquals(400, result.status());
                assertFalse(JSON.writeValueAsString(result.body()).contains(PDS_KEY));
            }
            var saved = admin.saveConfig(request("PUT", "/v1/admin/pds/config", JSON.writeValueAsString(configured())));
            assertEquals(200, saved.status());
            assertFalse(JSON.writeValueAsString(saved.body()).contains(PDS_KEY));
            assertFalse(JSON.writeValueAsString(saved.body()).contains(CF_KEY));
        }
    }
}
