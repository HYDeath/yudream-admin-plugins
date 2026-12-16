package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.http.PluginHttpPart;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.application.service.YmclEventBus;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** 发布时按 modid 查重；增量改名升级自动替换旧文件（报告 mod-update-conflicts-1216 场景 1.1 / 1.7 / 2.1 / 2.2）。 */
class YmclModIdDuplicateTest {
    final Documents documents = new Documents();
    {
        documents.save("ymcl_config", "domain", Map.of(
                online.yudream.base.plugin.ymcl.application.service.YmclDistributionAccess.LOGIN_REQUIRED_KEY, false));
    }
    final FileStore files = new FileStore();
    final YmclPdsMirrorService mirrors = new YmclPdsMirrorService(documents, files, new Remote(),
            (hash, size, urls, destination) -> Files.write(destination, new byte[0]), "test-drive", 1024,
            "https://downloads.example.com");
    final YmclMipPacksController controller = new YmclMipPacksController(files, documents, new YmclEventBus(), mirrors);

    static byte[] fabricJar(String modid, String version) throws Exception {
        return zip(Map.of("fabric.mod.json", ("{\"schemaVersion\":1,\"id\":\"" + modid + "\",\"version\":\"" + version + "\"}").getBytes(),
                "a/Payload.class", version.getBytes()));
    }

    static byte[] forgeJar(String modid, String version) throws Exception {
        return zip(Map.of("META-INF/mods.toml", ("modLoader=\"javafml\"\n[[mods]]\nmodId=\"" + modid + "\"\nversion=\"" + version + "\"\n").getBytes()));
    }

    PluginHttpRequest request(String path, Map<String, PluginHttpPart> parts) {
        return new PluginHttpRequest("POST", path, Map.of("Host", List.of("admin.example.com"),
                "X-Forwarded-Proto", List.of("https")), Map.of(), "", parts, null);
    }

    PluginHttpPart text(String name, String content) { return new PluginHttpPart(name, null, "text/plain", content.getBytes()); }

    byte[] pack(Map<String, byte[]> overrides, String mipJson) throws Exception {
        Map<String, Object> index = Map.of("formatVersion", 1, "game", "minecraft", "versionId", "1.0", "name", "pack",
                "dependencies", Map.of("minecraft", "1.20.1", "fabric-loader", "0.16.0"), "files", List.of());
        Map<String, byte[]> members = new LinkedHashMap<>();
        members.put("modrinth.index.json", JSON.writeValueAsBytes(index));
        overrides.forEach((path, bytes) -> members.put("overrides/" + path, bytes));
        if (mipJson != null) members.put("mip.json", mipJson.getBytes());
        return zip(members);
    }

    int ingest(String version, byte[] pack) {
        return controller.ingest(request("/mip/api/packs/demo/ingest", Map.of("version", text("version", version),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", pack)))).status();
    }

    @Test
    void fullIngestRejectsTwoFilesOfOneMod() throws Exception {
        Map<String, byte[]> mods = new LinkedHashMap<>();
        mods.put("mods/ours-1.0.jar", fabricJar("ours", "1.0"));
        mods.put("mods/ours-1.1.jar", fabricJar("ours", "1.1"));
        var response = controller.ingest(request("/mip/api/packs/demo/ingest", Map.of("version", text("version", "1.0"),
                "file", new PluginHttpPart("file", "pack.mrpack", "application/zip", pack(mods, null)))));
        assertEquals(400, response.status());
        assertTrue(String.valueOf(response.body()).contains("duplicate_modid"));
        assertTrue(String.valueOf(response.body()).contains("ours-1.0.jar"));
    }

    @Test
    void forgeAndFabricMetadataBothCountAndDifferentModsPass() throws Exception {
        Map<String, byte[]> mods = new LinkedHashMap<>();
        mods.put("mods/a.jar", forgeJar("shared", "1"));
        mods.put("mods/b.jar", fabricJar("other", "1"));
        mods.put("mods/sub/c.jar", fabricJar("shared", "2"));   // 子目录不被加载器扫描
        mods.put("config/readme.txt", "x".getBytes());
        assertEquals(200, ingest("1.0", pack(mods, null)));
        mods.put("mods/d.jar", fabricJar("shared", "3"));
        assertEquals(400, ingest("1.1", pack(mods, null)), "跨 loader 元数据同 modid 也算重复");
    }

    @Test
    void requiredPlusOptionalDuplicateIsRejectedButMutuallyExclusiveComponentsPass() throws Exception {
        Map<String, byte[]> mods = new LinkedHashMap<>();
        mods.put("mods/lib-a.jar", fabricJar("lib", "1"));
        mods.put("mods/lib-b.jar", fabricJar("lib", "2"));
        String optionalOnly = "{\"features\":[{\"id\":\"b\",\"name\":\"B\",\"files\":[\"mods/lib-b.jar\"]}]}";
        assertEquals(400, ingest("1.0", pack(mods, optionalOnly)), "必装 + 可选同 modid：勾选后重复");
        String exclusive = "{\"features\":[{\"id\":\"a\",\"name\":\"A\",\"files\":[\"mods/lib-a.jar\"],\"conflicts\":[\"b\"]},"
                + "{\"id\":\"b\",\"name\":\"B\",\"files\":[\"mods/lib-b.jar\"],\"conflicts\":[\"a\"]}]}";
        assertEquals(200, ingest("1.1", pack(mods, exclusive)), "互斥可选组件允许各带一个版本");
    }

    @Test
    void deltaWithRenamedJarReplacesTheOldFileOfTheSameMod() throws Exception {
        Map<String, byte[]> mods = new LinkedHashMap<>();
        mods.put("mods/ours-1.0.jar", fabricJar("ours", "1.0"));
        mods.put("mods/minimap.jar", fabricJar("minimap", "5"));
        assertEquals(200, ingest("1.0", pack(mods, null)));
        // 网页「发布单文件更新」：只发 changed，不发 deleted
        String delta = JSON.writeValueAsString(Map.of("baseVersion", "1.0", "version", "1.1",
                "changed", List.of(Map.of("path", "mods/ours-1.1.jar"))));
        var response = controller.ingestDelta(request("/mip/api/packs/demo/ingest/delta", Map.of("delta", text("delta", delta),
                "file0", new PluginHttpPart("file0", "ours-1.1.jar", "application/java-archive", fabricJar("ours", "1.1")))));
        assertEquals(200, response.status());
        @SuppressWarnings("unchecked")
        var report = (Map<String, Object>) response.body();
        assertEquals(List.of(Map.of("from", "mods/ours-1.0.jar", "to", "mods/ours-1.1.jar", "modid", "ours")), report.get("replaced"));
        @SuppressWarnings("unchecked")
        var paths = ((List<Map<String, Object>>) ((Map<String, Object>) report.get("manifest")).get("files")).stream()
                .map(entry -> String.valueOf(entry.get("path"))).sorted().toList();
        assertEquals(List.of("mods/minimap.jar", "mods/ours-1.1.jar"), paths, "旧版移除，其他模组不动");
    }

    @Test
    void deltaThatAddsASecondCopyInAnotherComponentIsRejected() throws Exception {
        Map<String, byte[]> mods = new LinkedHashMap<>();
        mods.put("mods/ours-1.0.jar", fabricJar("ours", "1.0"));
        assertEquals(200, ingest("1.0", pack(mods, null)));
        String delta = JSON.writeValueAsString(Map.of("baseVersion", "1.0", "version", "1.1",
                "added", List.of(Map.of("path", "mods/ours-extra.jar")),
                "features", List.of(Map.of("id", "extra", "name", "Extra", "files", List.of("mods/ours-extra.jar")))));
        var response = controller.ingestDelta(request("/mip/api/packs/demo/ingest/delta", Map.of("delta", text("delta", delta),
                "file0", new PluginHttpPart("file0", "ours-extra.jar", "application/java-archive", fabricJar("ours", "2.0")))));
        assertEquals(400, response.status(), "不同组件不自动替换，按重复拒绝");
    }
}
