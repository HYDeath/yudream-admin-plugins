package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsMirrorService;
import online.yudream.base.plugin.ymcl.application.service.YmclResourceProxyService;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsSettingsService;
import online.yudream.base.plugin.ymcl.application.dto.YmclPdsSettingsUpdate;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.support.PathSegments;

import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** PDS 管理设置、分页同步状态与补同步；读取配置只返回密钥是否已配置。 */
public final class YmclPdsAdminController {
    private final Supplier<YmclPdsMirrorService> mirrors;
    private final Supplier<Map<String, Object>> config;
    private final Supplier<YmclResourceProxyService> resources;
    private final YmclPdsSettingsService settings;

    public YmclPdsAdminController(YmclPdsMirrorService mirrors, Map<String, Object> config) {
        this(mirrors, config, null);
    }

    public YmclPdsAdminController(YmclPdsMirrorService mirrors, Map<String, Object> config, YmclResourceProxyService resources) {
        this.mirrors = () -> mirrors;
        var snapshot = Map.copyOf(config);
        this.config = () -> snapshot;
        this.resources = () -> resources;
        this.settings = null;
    }

    public YmclPdsAdminController(YmclPdsSettingsService settings) {
        this.settings = settings;
        this.mirrors = () -> settings.current().mirrors();
        this.resources = () -> settings.current().resources();
        this.config = () -> settings.current().publicView();
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/admin/pds/config", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse config(PluginHttpRequest request) {
        return PluginHttpResponse.json(200, config.get());
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/admin/pds/summary", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse summary(PluginHttpRequest request) {
        // 同一运行态快照，避免保存配置时拼接不同空间的数据。
        var runtime = settings == null ? null : settings.current();
        var mirrors = runtime == null ? this.mirrors.get() : runtime.mirrors();
        var resources = runtime == null ? this.resources.get() : runtime.resources();
        var view = new java.util.LinkedHashMap<String, Object>();
        view.put("enabled", mirrors.enabled());
        view.put("proxyEnabled", resources != null && resources.enabled());
        view.put("objects", mirrors.cacheSummary());
        view.put("resources", resources == null ? null : resources.cacheSummary());
        view.put("downloads", mirrors.downloadSummary());
        view.put("trafficAvailable", false);
        view.put("generatedAt", String.valueOf(System.currentTimeMillis()));
        return PluginHttpResponse.json(200, view);
    }

    @PluginHttpEndpoint(method = "PUT", path = "/v1/admin/pds/config", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse saveConfig(PluginHttpRequest request) {
        if (settings == null) return YmclSessionController.errorResponse(503, "settings_unavailable", "PDS 配置服务不可用");
        YmclPdsSettingsUpdate update;
        try {
            if (request.body() == null || request.body().length() > 32768) throw new IllegalArgumentException();
            update = new ObjectMapper().disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .readValue(request.body(), YmclPdsSettingsUpdate.class);
            if (update == null) throw new IllegalArgumentException();
        } catch (Exception e) { return YmclSessionController.errorResponse(400, "invalid_body", "PDS 配置格式错误"); }
        try { return PluginHttpResponse.json(200, settings.save(update)); }
        catch (IllegalArgumentException e) { return YmclSessionController.errorResponse(400, "invalid_config", e.getMessage()); }
        catch (RuntimeException e) { return YmclSessionController.errorResponse(500, "settings_save_failed", "PDS 配置保存失败，请稍后重试"); }
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/admin/pds/objects", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse objects(PluginHttpRequest request) {
        var mirrors = this.mirrors.get();
        try {
            int page = Integer.parseInt(query(request, "page", "1"));
            int size = Integer.parseInt(query(request, "size", "20"));
            String status = query(request, "status", null);
            String q = query(request, "q", null);
            if (page < 1 || size < 1 || size > 100 || (q != null && (q.length() > 128 || !q.matches("(?i)[a-f0-9]*"))) || (status != null
                    && !Set.of("pending", "syncing", "ready", "failed").contains(status))) throw new IllegalArgumentException();
            return PluginHttpResponse.json(200, mirrors.objectPage(page, size, status, q));
        } catch (IllegalArgumentException e) {
            return YmclSessionController.errorResponse(400, "invalid_query", "page/size/status 参数错误");
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/admin/pds/sync", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse sync(PluginHttpRequest request) {
        var mirrors = this.mirrors.get();
        if (!mirrors.enabled()) return YmclSessionController.errorResponse(503, "pds_disabled", "请先在 PDS 配置页面启用资源托管");
        Map<String, Object> body;
        try {
            body = new ObjectMapper().readValue(request.body(), new TypeReference<>() {});
            if (!(body.get("packId") instanceof String packId) || packId.isBlank()
                    || !(body.get("version") instanceof String version) || version.isBlank()) throw new IllegalArgumentException();
        } catch (Exception e) { return YmclSessionController.errorResponse(400, "invalid_body", "需要 packId 和 version"); }
        var result = mirrors.enqueueVersion((String) body.get("packId"), (String) body.get("version"));
        if (result.isEmpty()) {
            return YmclSessionController.errorResponse(404, "version_not_found", "找不到该整合包版本");
        }
        return PluginHttpResponse.json(200, result.get());
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/admin/pds/objects/{sha512}/retry", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse retry(PluginHttpRequest request) {
        var mirrors = this.mirrors.get();
        String hash = YmclPdsMirrorService.hash(PathSegments.segment(request.path(), 4));
        if (hash == null) return YmclSessionController.errorResponse(400, "invalid_sha512", "SHA512 格式错误");
        if (!mirrors.retry(hash)) return YmclSessionController.errorResponse(409, "retry_unavailable", "PDS 未启用、对象不存在或正在同步");
        return PluginHttpResponse.json(200, Map.of("queued", true, "sha512", hash));
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/admin/pds/resources", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse resources(PluginHttpRequest request) {
        var resources = this.resources.get();
        if (resources == null) return YmclSessionController.errorResponse(503, "resource_proxy_disabled", "资源缓存未启用");
        try {
            int page = Integer.parseInt(query(request, "page", "1"));
            int size = Integer.parseInt(query(request, "size", "20"));
            String provider = query(request, "provider", null), type = query(request, "type", null);
            String status = query(request, "status", null), q = query(request, "q", null);
            if (page < 1 || size < 1 || size > 100 || (q != null && q.length() > 128)
                    || (provider != null && !Set.of("modrinth", "curseforge").contains(provider))
                    || (type != null && !YmclResourceProxyService.TYPES.contains(type))
                    || (status != null && !YmclResourceProxyService.STATUSES.contains(status))) throw new IllegalArgumentException();
            return PluginHttpResponse.json(200, resources.resourcePage(page, size, provider, type, status, q));
        } catch (IllegalArgumentException e) {
            return YmclSessionController.errorResponse(400, "invalid_query", "page/size/provider/type/status/q 参数错误");
        }
    }

    @PluginHttpEndpoint(method = "POST", path = "/v1/admin/pds/resources/{id}/retry", permission = YmclAdapterPlugin.PUBLISH_PERMISSION)
    public PluginHttpResponse retryResource(PluginHttpRequest request) {
        var resources = this.resources.get();
        String id = PathSegments.segment(request.path(), 4);
        if (id == null || !id.matches("[a-f0-9]{64}")) return YmclSessionController.errorResponse(400, "invalid_resource_id", "资源 ID 格式错误");
        if (resources == null || !resources.retry(id)) return YmclSessionController.errorResponse(409, "retry_unavailable", "资源不存在、正在同步或队列已满");
        return PluginHttpResponse.json(200, Map.of("queued", true, "id", id));
    }

    private static String query(PluginHttpRequest request, String key, String fallback) {
        var values = request.query() == null ? null : request.query().get(key);
        return values == null || values.isEmpty() ? fallback : values.getFirst();
    }
}
