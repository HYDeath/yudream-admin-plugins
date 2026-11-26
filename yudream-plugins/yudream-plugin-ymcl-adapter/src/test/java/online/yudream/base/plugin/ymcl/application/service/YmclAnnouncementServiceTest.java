package online.yudream.base.plugin.ymcl.application.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.annotation.PluginHttpEndpoint;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import online.yudream.base.plugin.ymcl.bootstrap.YmclAdapterPlugin;
import online.yudream.base.plugin.ymcl.infrastructure.launcher.YmclAnnouncementProvider;
import online.yudream.base.plugin.ymcl.interfaces.controller.YmclAnnouncementController;
import online.yudream.base.plugin.ymcl.support.YmclPdsTestSupport;
import org.junit.jupiter.api.Test;

class YmclAnnouncementServiceTest {
	private final YmclPdsTestSupport.Documents documents = new YmclPdsTestSupport.Documents();
	private final YmclEventBus events = new YmclEventBus();
	private final YmclAnnouncementService service = new YmclAnnouncementService(documents, events);
	private final YmclAnnouncementProvider provider = new YmclAnnouncementProvider(service);

	private Map<String, Object> input(String title, boolean published, boolean pinned) {
		return Map.of("title", title, "body", "正文 " + title, "published", published, "pinned", pinned);
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> records(Map<String, Object> page) {
		return (List<Map<String, Object>>) page.get("records");
	}

	@Test
	void memberSeesMultiplePublishedAnnouncementsWithoutDraftTotalsOrAnonymousAccess() {
		service.save(null, input("第一条", true, false));
		service.save(null, input("置顶条目", true, true));
		service.save(null, input("未发布草稿", false, true));
		var page = (Map<String, Object>) provider.fetchData("announcements", new YmclDataContext(1, 20, 7L));
		assertEquals(2, page.get("total"));
		assertEquals(List.of("置顶条目", "第一条"), records(page).stream().map(row -> row.get("title")).toList());
		assertEquals(3, service.page(1, 20, false, "").get("total"));
		assertEquals(0, ((Map<?, ?>) provider.fetchData("announcements", new YmclDataContext(1, 20, null))).get("total"));
	}

	@Test
	void paginationSearchAndUnpublishRetainIdentityAndPublishTime() {
		var first = service.save(null, input("可编辑", true, false));
		String id = (String) first.get("id");
		service.save(null, input("第二条", true, true));
		assertEquals("可编辑", records(service.page(2, 1, true, "")).getFirst().get("title"));
		assertEquals(1, service.page(1, 20, true, "可编辑").get("total"));
		service.save(id, input("新标题", false, false));
		assertEquals(1, service.page(1, 20, true, "").get("total"));
		var republished = service.save(id, input("新标题", true, false));
		assertEquals(first.get("publishedAt"), republished.get("publishedAt"));
		assertEquals(id, republished.get("id"));
		assertEquals(0, records(service.page(Integer.MAX_VALUE, 50, true, "")).size());
		service.delete(id);
		assertEquals(1, service.page(1, 20, false, "").get("total"));
		assertEquals(5, events.currentSequence());
		assertThrows(IllegalArgumentException.class, () -> service.delete(id));
	}

	@Test
	void scansBeyondStorageBatchAndRejectsMalformedWrites() {
		for (int index = 0; index < 205; index++) service.save(null, input("公告 " + index, true, false));
		assertEquals(205, service.page(1, 500, true, "").get("total"));
		assertEquals(50, records(service.page(1, 500, true, "")).size());
		assertThrows(IllegalArgumentException.class, () -> service.save(null, null));
		assertThrows(IllegalArgumentException.class, () -> service.save(null, Map.of("title", " ", "body", "x")));
		assertThrows(IllegalArgumentException.class, () -> service.save("missing", input("标题", true, false)));
	}

	@Test
	void everyAdminEndpointRequiresDesignPermission() throws Exception {
		for (String method : List.of("page", "create", "update", "delete")) {
			var endpoint = YmclAnnouncementController.class.getMethod(method, PluginHttpRequest.class).getAnnotation(PluginHttpEndpoint.class);
			assertEquals(YmclAdapterPlugin.DESIGN_PERMISSION, endpoint.permission());
			assertTrue(endpoint.path().startsWith("/v1/admin/announcements"));
		}
	}
}
