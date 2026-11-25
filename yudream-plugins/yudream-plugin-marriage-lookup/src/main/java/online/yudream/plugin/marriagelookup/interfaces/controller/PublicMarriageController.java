package online.yudream.plugin.marriagelookup.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.marriagelookup.application.MarriageService;

/** Anonymous readers for the public marriage hall page. Names only, never UUIDs. */
public final class PublicMarriageController {
    private final MarriageService service;

    public PublicMarriageController(MarriageService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/status")
    public PluginHttpResponse status(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.status()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages")
    public PluginHttpResponse list(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.list(
                HttpSupport.query(request, "state"), HttpSupport.limit(request, 30, 100))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages/rank")
    public PluginHttpResponse rank(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.rank(
                HttpSupport.query(request, "type"), HttpSupport.limit(request, 50, 100))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages/overview")
    public PluginHttpResponse overview(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.overview()));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages/player/{query}")
    public PluginHttpResponse player(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(
                service.player(HttpSupport.segment(request, "/marriages/player/"))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages/{id}")
    public PluginHttpResponse details(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(
                service.detailsById(HttpSupport.segment(request, "/marriages/"))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/marriages/{id}/gifts")
    public PluginHttpResponse gifts(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(
                service.gifts(HttpSupport.segment(request, "/marriages/").replace("/gifts", ""))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/divorces")
    public PluginHttpResponse divorces(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.divorces(HttpSupport.limit(request, 100, 200))));
    }
}
