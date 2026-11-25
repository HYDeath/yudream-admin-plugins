package online.yudream.plugin.websitebridge.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitebridge.application.PublicBridgeService;

/** Anonymous endpoints replacing the three legacy website surfaces that have no owning plugin. */
public final class PublicBridgeController {
    private final PublicBridgeService service;

    public PublicBridgeController(PublicBridgeService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/server-status")
    public PluginHttpResponse serverStatus(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.serverStatus()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/staff-wall")
    public PluginHttpResponse staffWall(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.staff()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/build-gallery")
    public PluginHttpResponse buildGallery(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.gallery()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/status")
    public PluginHttpResponse status(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.status()));
    }
}
