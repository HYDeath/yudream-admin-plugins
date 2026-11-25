package online.yudream.plugin.websitecontent.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitecontent.application.ContentService;
import online.yudream.plugin.websitecontent.bootstrap.WebsiteContentPlugin;
import online.yudream.plugin.websitecontent.domain.ContentKind;

public final class AdminContentController {
    private final ContentService service;

    public AdminContentController(ContentService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/admin/content/{kind}", permission = WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse list(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.adminPage(
                ContentKind.parse(HttpSupport.segment(request, "/content/")),
                HttpSupport.positiveInt(request, "page", 1),
                Math.min(100, HttpSupport.positiveInt(request, "size", 20)))));
    }

    @PluginHttpEndpoint(method = "POST", path = "/admin/import", permission = WebsiteContentPlugin.MANAGE)
    public PluginHttpResponse importRecords(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.importRecords(request.body())));
    }
}
