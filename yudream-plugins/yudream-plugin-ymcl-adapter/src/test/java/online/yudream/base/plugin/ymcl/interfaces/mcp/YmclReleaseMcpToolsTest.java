package online.yudream.base.plugin.ymcl.interfaces.mcp;

import online.yudream.base.plugin.spi.system.ai.*;
import online.yudream.base.plugin.ymcl.application.service.*;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.controller.*;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.Documents;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.FileStore;
import org.junit.jupiter.api.Test;

import java.util.*;

import static online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class YmclReleaseMcpToolsTest {
    private final Documents documents = new Documents();
    private final FileStore files = new FileStore();
    private final YmclEventBus events = new YmclEventBus();
    private final YmclMipPacksController packs = new YmclMipPacksController(files, documents, events);
    private final List<PluginAiTool> tools = new YmclReleaseMcpTools(packs,
            new YmclMipController(null, documents, events, null, new YmclDistributionAccess(documents)),
            new YmclReleaseUploads(documents, files), () -> "https://panel.example").tools();

    @Test
    void publishesFullAndDeltaThroughMcpAndProducesLatestInstallArchive() throws Exception {
        var publisher = context(1L, List.of(YmclAdapterPlugin.PUBLISH_PERMISSION));
        byte[] archive = zip(Map.of("modrinth.index.json", JSON.writeValueAsBytes(Map.of("formatVersion", 1, "game", "minecraft", "name", "Demo",
                        "versionId", "1", "dependencies", Map.of("minecraft", "26.3", "fabric-loader", "0.19.5"), "files", List.of())),
                "overrides/config/old.txt", "old".getBytes(), "overrides/config/delete.txt", "delete".getBytes()));
        String initial = upload(publisher, archive);
        var publish = Map.<String, Object>of("packId", "demo", "version", "1", "uploadId", initial, "testOnly", true);
        assertEquals("1", call("ymcl_pack_publish", publisher, publish).get("version"));
        assertFalse(files.data.keySet().stream().anyMatch(key -> key.startsWith("release-uploads/")));
        var manifest = call("ymcl_pack_manifest", publisher, Map.of("packId", "demo", "version", "1", "size", 1));
        assertEquals(2, manifest.get("total"));
        assertEquals(1, ((List<?>) manifest.get("files")).size());

        String changed = upload(publisher, "new-config".getBytes());
        Map<String, Object> delta = Map.of("baseVersion", "1", "version", "2", "added", List.of(Map.of("path", "config/new.txt")),
                "deleted", List.of("config/delete.txt"), "moved", List.of(Map.of("from", "config/old.txt", "to", "config/renamed.txt")));
        call("ymcl_pack_delta_publish", publisher, Map.of("packId", "demo", "delta", delta, "uploadIds", List.of(changed)));
        var installed = unzip(files.data.get("packs/demo@2.mrpack"));
        assertArrayEquals("new-config".getBytes(), installed.get("overrides/config/new.txt"));
        assertArrayEquals("old".getBytes(), installed.get("overrides/config/renamed.txt"));
        assertFalse(installed.containsKey("overrides/config/delete.txt"));
        assertFalse(installed.containsKey("overrides/config/old.txt"));
        var versions = call("ymcl_pack_versions", publisher, Map.of("packId", "demo"));
        assertEquals("2", JSON.valueToTree(versions).get("versions").get(0).get("version").asText());
        var tester = context(1L, List.of(YmclAdapterPlugin.VIEW_PERMISSION, YmclDistributionAccess.TEST_VIEW, YmclDistributionAccess.TEST_DOWNLOAD));
        var download = call("ymcl_pack_download", tester, Map.of("packId", "demo", "version", "2"));
        assertArrayEquals(files.data.get("packs/demo@2.mrpack"), Base64.getDecoder().decode((String) download.get("contentBase64")));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_download", context(2L, List.of(YmclAdapterPlugin.VIEW_PERMISSION)), Map.of("packId", "demo", "version", "2")));
        String duplicate = upload(publisher, archive);
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_publish", publisher, Map.of("packId", "demo", "version", "1", "uploadId", duplicate)));
        assertEquals(2, ((List<?>) call("ymcl_pack_versions", publisher, Map.of("packId", "demo")).get("versions")).size());
    }

    @Test
    void toolSchemasAndExecutionRejectUntrustedIdentityScopeAndPaths() {
        assertEquals(14, tools.size());
        assertTrue(tools.stream().allMatch(tool -> tool.descriptor().allowedTriggers().contains("MCP")));
        assertEquals(14, tools.stream().map(tool -> tool.descriptor().name()).distinct().count());
        var publisher = context(1L, List.of(YmclAdapterPlugin.PUBLISH_PERMISSION));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_list", null, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_list", context(1L, List.of()), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_list", publisher, Map.of("ownerId", "other")));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_versions", publisher, Map.of("packId", "../private")));
        var noWriteGrant = new PluginAiExecutionContext(1L, null, null, null, null, "MCP", "trace",
                List.of("*"), List.of("ymcl_upload_begin"), List.of());
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_upload_begin", noWriteGrant,
                Map.of("filename", "client.mrpack", "totalBytes", 1, "sha256", "0".repeat(64))));
        String id = upload(publisher, "bytes".getBytes());
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_upload_status", context(2L, List.of("*")), Map.of("uploadId", id)));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_publish", publisher, Map.of("packId", "demo", "version", "1", "uploadId", id, "testOnly", "true")));
        assertThrows(IllegalArgumentException.class, () -> call("ymcl_pack_list", publisher, Map.of("size", 201)));
    }

    private String upload(PluginAiExecutionContext context, byte[] bytes) {
        String id = (String) call("ymcl_upload_begin", context, Map.of("filename", "client.mrpack", "totalBytes", bytes.length,
                "sha256", YmclReleaseUploads.hash(bytes))).get("uploadId");
        call("ymcl_upload_chunk", context, Map.of("uploadId", id, "offset", 0, "contentBase64", Base64.getEncoder().encodeToString(bytes)));
        return id;
    }

    private PluginAiExecutionContext context(Long user, List<String> permissions) {
        var names = tools.stream().map(tool -> tool.descriptor().name()).toList();
        return new PluginAiExecutionContext(user, null, null, null, null, "MCP", "trace", permissions, names, names);
    }

    private Map<String, Object> call(String name, PluginAiExecutionContext context, Map<String, Object> arguments) {
        return tools.stream().filter(tool -> tool.descriptor().name().equals(name)).findFirst().orElseThrow()
                .execute(context, new PluginAiToolCall(name, arguments)).payload();
    }
}
