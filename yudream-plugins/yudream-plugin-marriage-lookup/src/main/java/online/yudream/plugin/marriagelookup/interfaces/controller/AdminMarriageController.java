package online.yudream.plugin.marriagelookup.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.marriagelookup.application.MarriageImportService;
import online.yudream.plugin.marriagelookup.bootstrap.MarriageLookupPlugin;

public final class AdminMarriageController {
    private final MarriageImportService imports;

    public AdminMarriageController(MarriageImportService imports) {
        this.imports = imports;
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import", permission = MarriageLookupPlugin.MANAGE)
    public PluginHttpResponse importSnapshot(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(imports.importSnapshot(request.body())));
    }
}
