package online.yudream.base.plugin.ymcl.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.ymcl.application.service.YmclDownloadTokenService;
import online.yudream.base.plugin.ymcl.application.service.YmclResourceProxyService;
import online.yudream.base.plugin.ymcl.application.service.YmclPdsSettingsService;
import online.yudream.base.plugin.ymcl.domain.resource.YmclResourceRequest;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** MCIM 风格文件路径。默认接受现有下载令牌，令牌不会转发到官方 CDN 或 PDS。 */
public final class YmclResourceProxyController {
    private record Access(YmclResourceProxyService resources, String auth) {}
    private final Supplier<Access> access;
    private final YmclDownloadTokenService tokens;

    public YmclResourceProxyController(YmclResourceProxyService resources, YmclDownloadTokenService tokens, String auth) {
        this.access = () -> new Access(resources, auth);
        this.tokens = tokens;
    }

    public YmclResourceProxyController(YmclPdsSettingsService settings, YmclDownloadTokenService tokens) {
        this.access = () -> {
            var runtime = settings.current();
            return new Access(runtime.resources(), runtime.auth());
        };
        this.tokens = tokens;
    }

    @PluginHttpEndpoint(method = "GET", path = "/v1/proxy/data/{projectId}/versions/{versionId}/{filename}", wrapResult = false)
    public PluginHttpResponse modrinth(PluginHttpRequest request) { return respond(request, false); }

    @PluginHttpEndpoint(method = "HEAD", path = "/v1/proxy/data/{projectId}/versions/{versionId}/{filename}", wrapResult = false)
    public PluginHttpResponse modrinthHead(PluginHttpRequest request) { return respond(request, true); }

    @PluginHttpEndpoint(method = "GET", path = "/v1/proxy/files/{prefix}/{suffix}/{filename}", wrapResult = false)
    public PluginHttpResponse curseforge(PluginHttpRequest request) { return respond(request, false); }

    @PluginHttpEndpoint(method = "HEAD", path = "/v1/proxy/files/{prefix}/{suffix}/{filename}", wrapResult = false)
    public PluginHttpResponse curseforgeHead(PluginHttpRequest request) { return respond(request, true); }

    private PluginHttpResponse respond(PluginHttpRequest request, boolean head) {
        var current = access.get();
        var resources = current.resources();
        var values = request.query() == null ? null : request.query().get("key");
        String key = values == null || values.size() != 1 ? null : values.getFirst();
        if (!"public".equals(current.auth()) && (key == null || key.length() > 1024 || tokens.userIdOf(key) == null)) {
            return PluginHttpResponse.rawJson(401, Map.of("error", "download_token_required", "message", "需要有效下载令牌"));
        }
        if (!resources.enabled()) return PluginHttpResponse.rawJson(503, Map.of("error", "resource_proxy_disabled", "message", "资源缓存未启用"));
        try {
            var result = resources.download(YmclResourceRequest.fromPluginPath(request.path()), head);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Cache-Control", "no-store");
            headers.put("Referrer-Policy", "no-referrer");
            headers.put("X-YMCL-Cache", result.status());
            if (head && result.size() != null) {
                headers.put("Content-Length", String.valueOf(result.size()));
                headers.put("Accept-Ranges", "bytes");
                if (result.sha512() != null) headers.put("ETag", "\"" + result.sha512() + "\"");
                return new PluginHttpResponse(200, headers, "application/octet-stream", new byte[0], false);
            }
            headers.put("Location", result.url());
            if (!head) resources.recordDownload("hit".equals(result.status()));
            return new PluginHttpResponse(302, headers, "application/octet-stream", new byte[0], false);
        } catch (IllegalArgumentException e) {
            return PluginHttpResponse.rawJson(400, Map.of("error", "invalid_resource", "message", "资源路径格式错误"));
        }
    }
}
