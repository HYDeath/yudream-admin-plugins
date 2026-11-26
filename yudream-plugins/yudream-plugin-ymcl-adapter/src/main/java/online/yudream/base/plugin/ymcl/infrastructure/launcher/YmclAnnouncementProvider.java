package online.yudream.base.plugin.ymcl.infrastructure.launcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import online.yudream.base.plugin.ymcl.api.YmclDataSourceDescriptor;
import online.yudream.base.plugin.ymcl.api.YmclPageDescriptor;
import online.yudream.base.plugin.ymcl.application.service.YmclAnnouncementService;

public final class YmclAnnouncementProvider implements YmclContributionProvider {
	private final YmclAnnouncementService service;
	public YmclAnnouncementProvider(YmclAnnouncementService service) { this.service = service; }
	@Override public String providerCode() { return "ymcl-adapter"; }
	@Override public List<YmclPageDescriptor> pages() { return List.of(); }
	@Override public List<YmclDataSourceDescriptor> dataSources() { return List.of(new YmclDataSourceDescriptor("announcements", "域公告", 1, 30)); }
	@Override public Object fetchData(String sourceCode, YmclDataContext context) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("schemaVersion", 1);
		result.putAll(context.userId() == null || !"announcements".equals(sourceCode)
				? Map.of("records", List.of(), "total", 0)
				: service.page(context.page(), context.pageSize(), true, context.param("keyword")));
		result.put("actions", List.of());
		result.put("itemActions", List.of());
		return result;
	}
}
