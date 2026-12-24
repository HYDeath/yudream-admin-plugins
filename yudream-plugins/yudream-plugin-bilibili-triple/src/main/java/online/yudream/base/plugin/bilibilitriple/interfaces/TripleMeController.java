package online.yudream.base.plugin.bilibilitriple.interfaces;

import java.util.Map;
import online.yudream.base.plugin.bilibilitriple.application.TripleService;
import online.yudream.base.plugin.bilibilitriple.bootstrap.BilibiliTriplePlugin;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;

public final class TripleMeController {
    private final TripleService service;
    public TripleMeController(TripleService service) { this.service = service; }
    @PluginHttpEndpoint(method="GET", path="/me/meta", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse meta(PluginHttpRequest request) { return HttpSupport.guard(service::meta); }
    @PluginHttpEndpoint(method="GET", path="/me/videos", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse videos(PluginHttpRequest request) { return HttpSupport.guard(() -> Map.of("videos", service.videos())); }
    @PluginHttpEndpoint(method="GET", path="/me/status", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse status(PluginHttpRequest request) { return HttpSupport.guard(() -> service.status(HttpSupport.user(request))); }
    @PluginHttpEndpoint(method="POST", path="/me/comment/start", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse comment(PluginHttpRequest request) { return HttpSupport.guard(() -> service.startComment(HttpSupport.user(request))); }
    @PluginHttpEndpoint(method="POST", path="/me/comment/check", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse commentCheck(PluginHttpRequest request) { return HttpSupport.guard(() -> service.checkComment(HttpSupport.user(request))); }
    @PluginHttpEndpoint(method="POST", path="/me/qr/start", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse start(PluginHttpRequest request) { return HttpSupport.guard(() -> service.startQr(HttpSupport.user(request), Boolean.TRUE.equals(HttpSupport.body(request).get("consent")), Boolean.TRUE.equals(HttpSupport.body(request).get("remember")))); }
    @PluginHttpEndpoint(method="POST", path="/me/qr/poll", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse poll(PluginHttpRequest request) { return HttpSupport.guard(() -> service.pollScan(HttpSupport.user(request), String.valueOf(HttpSupport.body(request).getOrDefault("ticket", "")))); }
    @PluginHttpEndpoint(method="POST", path="/me/binding/confirm", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse confirm(PluginHttpRequest request) { return HttpSupport.guard(() -> service.confirm(HttpSupport.user(request))); }
    @PluginHttpEndpoint(method="POST", path="/me/session/reset", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse reset(PluginHttpRequest request) { return HttpSupport.guard(() -> { service.reset(HttpSupport.user(request)); return Map.of("reset", true); }); }
    @PluginHttpEndpoint(method="POST", path="/me/check", permission=BilibiliTriplePlugin.USE_PERMISSION)
    public PluginHttpResponse check(PluginHttpRequest request) { return HttpSupport.guard(() -> service.check(HttpSupport.user(request))); }
}
