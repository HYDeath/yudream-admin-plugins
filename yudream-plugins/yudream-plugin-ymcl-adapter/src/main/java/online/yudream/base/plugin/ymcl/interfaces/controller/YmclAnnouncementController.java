package online.yudream.base.plugin.ymcl.interfaces.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.ymcl.application.service.YmclAnnouncementService;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.interfaces.support.PathSegments;

/** 域管理员维护公告；全部管理接口要求设计权限。 */
public final class YmclAnnouncementController {
	private final YmclAnnouncementService service;
	public YmclAnnouncementController(YmclAnnouncementService service) { this.service = service; }

	@PluginHttpEndpoint(method = "GET", path = "/v1/admin/announcements", permission = YmclAdapterPlugin.DESIGN_PERMISSION)
	public PluginHttpResponse page(PluginHttpRequest request) {
		return PluginHttpResponse.ok(service.page(YmclDataController.intParam(request, "page", 1),
				YmclDataController.intParam(request, "size", 20), false, YmclDataController.flattenQuery(request).get("keyword")));
	}

	@PluginHttpEndpoint(method = "POST", path = "/v1/admin/announcements", permission = YmclAdapterPlugin.DESIGN_PERMISSION)
	public PluginHttpResponse create(PluginHttpRequest request) { return save(null, request); }

	@PluginHttpEndpoint(method = "PUT", path = "/v1/admin/announcements/{id}", permission = YmclAdapterPlugin.DESIGN_PERMISSION)
	public PluginHttpResponse update(PluginHttpRequest request) { return save(PathSegments.segment(request.path(), 3), request); }

	@PluginHttpEndpoint(method = "DELETE", path = "/v1/admin/announcements/{id}", permission = YmclAdapterPlugin.DESIGN_PERMISSION)
	public PluginHttpResponse delete(PluginHttpRequest request) {
		try {
			service.delete(PathSegments.segment(request.path(), 3));
			return PluginHttpResponse.ok(Map.of("deleted", true));
		} catch (IllegalArgumentException error) {
			return YmclSessionController.errorResponse(400, "announcement_rejected", error.getMessage());
		}
	}

	private PluginHttpResponse save(String id, PluginHttpRequest request) {
		try {
			Map<String, Object> body = new ObjectMapper().readValue(request.body(), new TypeReference<>() {});
			return PluginHttpResponse.ok(service.save(id, body));
		} catch (IllegalArgumentException error) {
			return YmclSessionController.errorResponse(400, "announcement_rejected", error.getMessage());
		} catch (com.fasterxml.jackson.core.JsonProcessingException error) {
			return YmclSessionController.errorResponse(400, "invalid_body", "请求体必须是公告 JSON");
		}
	}
}
