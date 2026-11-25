package online.yudream.plugin.websitebridge.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitebridge.application.ContentImportService;
import online.yudream.plugin.websitebridge.application.SettingsService;
import online.yudream.plugin.websitebridge.bootstrap.WebsiteBridgePlugin;

public final class AdminBridgeController {
    private final ContentImportService imports;
    private final SettingsService settings;
    private final ObjectMapper json = new ObjectMapper();

    public AdminBridgeController(ContentImportService imports, SettingsService settings) {
        this.imports = imports;
        this.settings = settings;
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import/staff", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse importStaff(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(imports.importStaff(request.body())));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import/gallery", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse importGallery(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(imports.importGallery(request.body())));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/server-status", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse setServerStatus(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(imports.importServerStatus(request.body())));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings/schema", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse settingsSchema(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(settings.schema()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse settingsRead(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(Map.of("values", settings.values())));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings", permission = WebsiteBridgePlugin.MANAGE)
    public PluginHttpResponse settingsUpdate(PluginHttpRequest request) {
        return HttpSupport.guard(() -> {
            Map<String, Object> patch = new LinkedHashMap<>();
            try {
                var body = json.readTree(request.body());
                if (body == null || !body.isObject()) {
                    throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                            400, "INVALID_SETTING", "请求必须是 JSON 对象");
                }
                body.fields().forEachRemaining(entry -> {
                    var value = entry.getValue();
                    if (value == null || value.isNull()) return;
                    patch.put(entry.getKey(), switch (value.getNodeType()) {
                        case BOOLEAN -> value.asBoolean();
                        case NUMBER -> value.asInt();
                        case ARRAY -> {
                            java.util.List<String> items = new java.util.ArrayList<>();
                            value.forEach(item -> items.add(item.asText("")));
                            yield items;
                        }
                        default -> value.asText("");
                    });
                });
            } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
                throw new online.yudream.plugin.websitebridge.domain.BridgeException(
                        400, "INVALID_SETTING", "设置 JSON 无效");
            }
            return PluginHttpResponse.ok(Map.of("values", settings.update(patch)));
        });
    }
}
