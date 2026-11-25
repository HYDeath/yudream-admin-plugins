package online.yudream.plugin.litebansquery.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.litebansquery.application.SnapshotService;

public final class PublicSnapshotController {
    private final SnapshotService service;

    public PublicSnapshotController(SnapshotService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/status")
    public PluginHttpResponse status(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.status()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/history")
    public PluginHttpResponse history(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.history(
                HttpSupport.query(request, "player", false),
                HttpSupport.positiveInt(request, "page", 1, Integer.MAX_VALUE),
                HttpSupport.positiveInt(request, "limit", 10, 200))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/evidence")
    public PluginHttpResponse evidence(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.evidence(
                HttpSupport.query(request, "type", true), HttpSupport.query(request, "id", true))));
    }
}
