package online.yudream.base.plugin.accountidentity.interfaces;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.accountidentity.bootstrap.AccountIdentityPlugin;
import online.yudream.base.plugin.accountidentity.migration.LegacyMigrationService;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;

import java.util.List;
import java.util.Map;

/** Admin-only preview/import boundary for legacy website rows. */
public final class LegacyMigrationController {
    private final LegacyMigrationService migration;
    private final ObjectMapper mapper = new ObjectMapper();

    public LegacyMigrationController(LegacyMigrationService migration) {
        this.migration = migration;
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/migration/preview",
            permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse preview(PluginHttpRequest request) {
        return run(request, false);
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/migration/import",
            permission = AccountIdentityPlugin.MANAGE_PERMISSION)
    public PluginHttpResponse importRows(PluginHttpRequest request) {
        return run(request, true);
    }

    private PluginHttpResponse run(PluginHttpRequest request, boolean write) {
        try {
            Map<String, Object> body = mapper.readValue(request.body(), new TypeReference<>() {});
            Object value = body.get("records");
            if (!(value instanceof List<?> list) || list.size() > 1000 || list.stream().anyMatch(item -> !(item instanceof Map))) {
                return error(400, "records 必须是最多 1000 条 JSON 对象的数组");
            }
            List<Map<String, Object>> records = list.stream().map(item -> (Map<String, Object>) item).toList();
            return new PluginHttpResponse(200, Map.of("Cache-Control", "no-store"), "application/json",
                    write ? migration.importRows(records) : migration.preview(records), false);
        } catch (Exception exception) {
            return error(400, exception.getMessage() == null ? "迁移数据格式无效" : exception.getMessage());
        }
    }

    private static PluginHttpResponse error(int status, String message) {
        return new PluginHttpResponse(status, Map.of("Cache-Control", "no-store"), "application/json",
                Map.of("code", status, "message", message), false);
    }
}
