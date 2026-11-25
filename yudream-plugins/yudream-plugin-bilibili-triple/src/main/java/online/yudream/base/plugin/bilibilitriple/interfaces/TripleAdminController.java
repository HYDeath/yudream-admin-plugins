package online.yudream.base.plugin.bilibilitriple.interfaces;

import java.util.Map;
import online.yudream.base.plugin.bilibilitriple.application.*;
import online.yudream.base.plugin.bilibilitriple.bootstrap.BilibiliTriplePlugin;
import online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.*;

public final class TripleAdminController {
    private final SettingsService settings;
    private final TripleService service;
    private final UpstreamGuard upstream;
    public TripleAdminController(SettingsService settings, TripleService service, UpstreamGuard upstream) { this.settings = settings; this.service = service; this.upstream = upstream; }
    @PluginHttpEndpoint(method="GET", path="/admin/settings/schema", permission=BilibiliTriplePlugin.MANAGE_PERMISSION)
    public PluginHttpResponse schema(PluginHttpRequest request) { return HttpSupport.guard(settings::schema); }
    @PluginHttpEndpoint(method="GET", path="/admin/settings", permission=BilibiliTriplePlugin.MANAGE_PERMISSION)
    public PluginHttpResponse settings(PluginHttpRequest request) { return HttpSupport.guard(() -> Map.of("values", settings.effective(), "upstream", upstream.state())); }
    @PluginHttpEndpoint(method="PUT", path="/admin/settings", permission=BilibiliTriplePlugin.MANAGE_PERMISSION)
    public PluginHttpResponse save(PluginHttpRequest request) { return HttpSupport.guard(() -> Map.of("values", settings.update(HttpSupport.body(request)))); }
    @PluginHttpEndpoint(method="GET", path="/admin/bindings", permission=BilibiliTriplePlugin.MANAGE_PERMISSION)
    public PluginHttpResponse bindings(PluginHttpRequest request) { return HttpSupport.guard(() -> service.adminBindings(HttpSupport.integer(request, "page", 1, 100000), HttpSupport.integer(request, "size", 20, 100), HttpSupport.query(request, "keyword"))); }
    @PluginHttpEndpoint(method="POST", path="/admin/bindings/{userId}/unbind", permission=BilibiliTriplePlugin.MANAGE_PERMISSION)
    public PluginHttpResponse unbind(PluginHttpRequest request) {
        return HttpSupport.guard(() -> { service.adminUnbind(HttpSupport.target(request), HttpSupport.user(request), String.valueOf(HttpSupport.body(request).getOrDefault("reason", ""))); return Map.of("unbound", true); });
    }
}
