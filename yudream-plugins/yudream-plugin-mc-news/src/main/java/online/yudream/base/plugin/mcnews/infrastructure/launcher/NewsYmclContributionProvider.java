package online.yudream.base.plugin.mcnews.infrastructure.launcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.mcnews.application.NewsFeedService;
import online.yudream.base.plugin.mcnews.bootstrap.McNewsPlugin;
import online.yudream.base.plugin.mcnews.domain.NewsArticle;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import online.yudream.base.plugin.ymcl.api.YmclDataSourceDescriptor;
import online.yudream.base.plugin.ymcl.api.YmclPageDescriptor;

/** 将现有新闻缓存贡献给启动器；不暴露订阅、推送目标和管理统计。 */
public final class NewsYmclContributionProvider implements YmclContributionProvider {
	private final NewsFeedService feed;
	public NewsYmclContributionProvider(NewsFeedService feed) { this.feed = feed; }
	@Override public String providerCode() { return McNewsPlugin.CODE; }
	@Override public List<YmclPageDescriptor> pages() { return List.of(); }
	@Override public List<YmclDataSourceDescriptor> dataSources() { return List.of(new YmclDataSourceDescriptor("news", "MC 新闻", 1, 60)); }
	@Override public Object fetchData(String sourceCode, YmclDataContext context) {
		boolean allowed = context.userId() != null && context.permissions().stream().anyMatch(permission ->
				"*".equals(permission) || McNewsPlugin.USE_PERMISSION.equals(permission)
				|| (permission.endsWith(":*") && McNewsPlugin.USE_PERMISSION.startsWith(permission.substring(0, permission.length() - 1))));
		if (!allowed || !"news".equals(sourceCode)) return envelope(List.of(), 0);
		var page = feed.pageNews(Math.max(1, Math.min(Integer.MAX_VALUE / 50, context.page())), Math.max(1, Math.min(50, context.pageSize())), context.param("sourceId"), context.param("keyword"));
		return envelope(page.records().stream().map(NewsYmclContributionProvider::view).toList(), page.total());
	}
	private static Map<String, Object> envelope(List<?> records, long total) {
		return Map.of("schemaVersion", 1, "records", records, "total", total, "actions", List.of(),
				"itemActions", List.of(Map.of("code", "read-original", "title", "阅读原文", "kind", "client:open-url", "primary", true, "params", Map.of("url", "{{item.url}}"))));
	}
	private static Map<String, Object> view(NewsArticle article) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", article.id());
		row.put("title", article.title());
		row.put("summary", article.summary() == null ? "" : article.summary());
		row.put("body", article.body());
		row.put("url", article.url() == null ? "" : article.url());
		row.put("cover", article.imageUrl() == null ? "" : article.imageUrl());
		row.put("source", article.sourceName() == null ? "MC 新闻" : article.sourceName());
		row.put("publishedAt", Long.toString(article.publishedAt() > 0 ? article.publishedAt() : article.discoveredAt()));
		return row;
	}
}
