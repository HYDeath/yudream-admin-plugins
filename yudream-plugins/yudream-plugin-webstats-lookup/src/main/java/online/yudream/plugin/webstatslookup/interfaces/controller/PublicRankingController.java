package online.yudream.plugin.webstatslookup.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.webstatslookup.application.RankingService;

/** Anonymous readers for the public ranking page. */
public final class PublicRankingController {
    private final RankingService service;

    public PublicRankingController(RankingService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/status")
    public PluginHttpResponse status(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.status()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/meta")
    public PluginHttpResponse meta(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.meta()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/rankings")
    public PluginHttpResponse board(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.board(
                HttpSupport.query(request, "type"),
                HttpSupport.query(request, "mode"),
                HttpSupport.limit(request, 50, 200),
                HttpSupport.query(request, "search"))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/rankings/player/{query}")
    public PluginHttpResponse player(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.player(
                segment(request), HttpSupport.query(request, "mode"))));
    }

    private static String segment(PluginHttpRequest request) {
        String path = request.path();
        int offset = path == null ? -1 : path.lastIndexOf("/player/");
        if (offset < 0) throw new online.yudream.plugin.webstatslookup.domain.StatsException(400, "INVALID_PATH", "路径参数缺失");
        String value = path.substring(offset + "/player/".length());
        if (value.isEmpty() || value.contains("/") || value.contains("%")) {
            throw new online.yudream.plugin.webstatslookup.domain.StatsException(400, "INVALID_PATH", "路径参数无效");
        }
        return value;
    }
}
