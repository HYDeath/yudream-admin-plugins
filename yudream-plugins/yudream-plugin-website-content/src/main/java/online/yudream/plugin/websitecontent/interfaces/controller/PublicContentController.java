package online.yudream.plugin.websitecontent.interfaces.controller;

import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitecontent.application.ContentService;
import online.yudream.plugin.websitecontent.domain.ContentKind;

/** Anonymous endpoints; the host wraps PluginHttpResponse.ok, never the legacy success/data protocol. */
public final class PublicContentController {
    private final ContentService service;

    public PublicContentController(ContentService service) {
        this.service = service;
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/news")
    public PluginHttpResponse news(PluginHttpRequest request) {
        return list(ContentKind.NEWS);
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/news/{id}")
    public PluginHttpResponse newsDetail(PluginHttpRequest request) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(
                service.publicNews(HttpSupport.segment(request, "/news/"))));
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/changelogs")
    public PluginHttpResponse changelogs(PluginHttpRequest request) {
        return list(ContentKind.CHANGELOGS);
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/milestones")
    public PluginHttpResponse milestones(PluginHttpRequest request) {
        return list(ContentKind.MILESTONES);
    }

    @PluginHttpEndpoint(method = "GET", path = "/public/todo-logs")
    public PluginHttpResponse todoLogs(PluginHttpRequest request) {
        return list(ContentKind.TODO_LOGS);
    }

    private PluginHttpResponse list(ContentKind kind) {
        return HttpSupport.guard(() -> PluginHttpResponse.ok(service.publicList(kind)));
    }
}
