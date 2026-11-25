package online.yudream.plugin.litebansquery.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.litebansquery.application.SnapshotService;
import online.yudream.plugin.litebansquery.bootstrap.LitebansQueryPlugin;

public final class AdminSnapshotController {
    private final SnapshotService service;

    public AdminSnapshotController(SnapshotService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import", permission = LitebansQueryPlugin.MANAGE)
    public PluginHttpResponse importRecords(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.importHistory(request.body())));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/evidence/import", permission = LitebansQueryPlugin.MANAGE)
    public PluginHttpResponse importEvidence(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.importEvidence(request.body())));
    }
}
