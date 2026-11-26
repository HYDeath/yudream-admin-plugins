package online.yudream.base.plugin.geetest.interfaces.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.geetest.application.GeetestAuditService;
import online.yudream.base.plugin.geetest.application.GeetestSettingsService;
import online.yudream.base.plugin.geetest.domain.GeetestSettings;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 后台配置与审计查询（需 {@code plugin:geetest-captcha:manage} 权限）。
 *
 * <p>读接口永远不回 captchaKey，只回 {@code captchaKeyConfigured}；
 * 写接口接受明文 key 后立即写入宿主加密存储，响应里同样不回显。</p>
 */
public class GeetestAdminController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final GeetestSettingsService settingsService;
    private final GeetestAuditService audit;
    private final PluginDocumentStore documents;

    public GeetestAdminController(GeetestSettingsService settingsService, GeetestAuditService audit,
                                  PluginDocumentStore documents) {
        this.settingsService = settingsService;
        this.audit = audit;
        this.documents = documents;
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/settings")
    public PluginHttpResponse settings(PluginHttpRequest request) {
        return PluginHttpResponse.ok(settingsService.toView(settingsService.load()));
    }

    @PluginHttpEndpoint(method = "PUT", path = "/admin/settings")
    public PluginHttpResponse saveSettings(PluginHttpRequest request) {
        Map<String, Object> payload;
        try {
            payload = JSON.readValue(request.body() == null ? "{}" : request.body(), Map.class);
        } catch (Exception e) {
            return PluginHttpResponse.json(400, Map.of("error", "invalid_request", "message", "请求格式不正确"));
        }
        GeetestSettings current = settingsService.load();
        GeetestSettings next = new GeetestSettings(
                bool(payload, "enabled", current.enabled()),
                text(payload, "captchaId", current.captchaId()),
                current.captchaKeyConfigured(),
                bool(payload, "offlineEnabled", current.offlineEnabled()),
                bool(payload, "riskControlEnabled", current.riskControlEnabled()),
                number(payload, "maxFailures", current.maxFailures()),
                number(payload, "banMinutes", current.banMinutes()),
                textSet(payload, "whitelistIps"),
                textSet(payload, "whitelistUuids"),
                number(payload, "validateTimeoutMs", current.validateTimeoutMs()),
                number(payload, "validateRetry", current.validateRetry()),
                text(payload, "validateEndpoint", current.validateEndpoint()),
                number(payload, "ticketTtlSeconds", current.ticketTtlSeconds()),
                number(payload, "failureWindowMinutes", current.failureWindowMinutes()));
        // captchaKey 缺省（字段不存在）= 不改动；空串 = 清除
        String captchaKey = payload.containsKey("captchaKey") ? String.valueOf(payload.get("captchaKey")) : null;
        GeetestSettings saved = settingsService.save(next, captchaKey);
        return PluginHttpResponse.ok(settingsService.toView(saved));
    }

    /** 失败审计分页查询，供风控排查。 */
    @PluginHttpEndpoint(method = "GET", path = "/admin/audit")
    public PluginHttpResponse audit(PluginHttpRequest request) {
        int page = intQuery(request, "page", 1);
        int size = Math.min(100, Math.max(1, intQuery(request, "size", 20)));
        List<Map<String, Object>> records = documents.findAll(GeetestAuditService.COLLECTION, Math.max(1, page), size);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("records", records);
        body.put("total", documents.count(GeetestAuditService.COLLECTION));
        body.put("page", page);
        body.put("size", size);
        return PluginHttpResponse.ok(body);
    }

    private static int intQuery(PluginHttpRequest request, String key, int fallback) {
        if (request.query() == null) {
            return fallback;
        }
        List<String> values = request.query().get(key);
        if (values == null || values.isEmpty() || values.get(0) == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(values.get(0).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean bool(Map<String, Object> payload, String key, boolean fallback) {
        Object value = payload.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static String text(Map<String, Object> payload, String key, String fallback) {
        Object value = payload.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static int number(Map<String, Object> payload, String key, int fallback) {
        Object value = payload.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Set<String> textSet(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        if (!(value instanceof Collection<?> items)) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object item : items) {
            if (item != null && !String.valueOf(item).isBlank()) {
                out.add(String.valueOf(item).trim());
            }
        }
        return out;
    }

    @SuppressWarnings("unused")
    private static List<String> emptyList() {
        return new ArrayList<>();
    }
}
