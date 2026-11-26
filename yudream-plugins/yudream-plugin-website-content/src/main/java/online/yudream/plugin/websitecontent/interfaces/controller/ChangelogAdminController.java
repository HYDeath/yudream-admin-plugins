package online.yudream.plugin.websitecontent.interfaces.controller;

import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.plugin.websitecontent.application.ChangelogService;
import online.yudream.plugin.websitecontent.bootstrap.WebsiteContentPlugin;
import online.yudream.plugin.websitecontent.domain.ContentException;

/** Admin authoring for site changelogs: drafts, edits, publish/unpublish and delete. */
public final class ChangelogAdminController {
	private final ChangelogService service;

	public ChangelogAdminController(ChangelogService service) {
		this.service = service;
	}

	@PluginHttpEndpoint(method = "GET", path = "/admin/changelogs", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse list() {
		return HttpSupport.guard(() -> PluginHttpResponse.ok(Map.of("records", service.list())));
	}

	@PluginHttpEndpoint(method = "POST", path = "/admin/changelogs", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse create(PluginHttpRequest request) {
		return HttpSupport.guard(() -> PluginHttpResponse.ok(service.create(request.body())));
	}

	@PluginHttpEndpoint(method = "PUT", path = "/admin/changelogs/{id}", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse update(PluginHttpRequest request) {
		return HttpSupport.guard(() -> PluginHttpResponse.ok(service.update(id(request), request.body())));
	}

	@PluginHttpEndpoint(method = "POST", path = "/admin/changelogs/{id}/publish", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse publish(PluginHttpRequest request) {
		return HttpSupport.guard(() -> PluginHttpResponse.ok(service.setPublished(id(request), true)));
	}

	@PluginHttpEndpoint(method = "POST", path = "/admin/changelogs/{id}/unpublish", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse unpublish(PluginHttpRequest request) {
		return HttpSupport.guard(() -> PluginHttpResponse.ok(service.setPublished(id(request), false)));
	}

	@PluginHttpEndpoint(method = "DELETE", path = "/admin/changelogs/{id}", permission = WebsiteContentPlugin.MANAGE)
	public PluginHttpResponse delete(PluginHttpRequest request) {
		return HttpSupport.guard(() -> {
			service.delete(id(request));
			return PluginHttpResponse.ok(Map.of("deleted", true));
		});
	}

	private static String id(PluginHttpRequest request) {
		String path = request.path() == null ? "" : request.path();
		String[] parts = path.split("/changelogs/", 2);
		if (parts.length != 2) throw new ContentException(400, "INVALID_PATH", "路径参数缺失");
		return parts[1].split("/", 2)[0];
	}
}
