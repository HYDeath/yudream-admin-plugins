package online.yudream.base.plugin.mcnews.application;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import online.yudream.base.plugin.mcnews.domain.NewsArticle;
import online.yudream.base.plugin.mcnews.infrastructure.McNewsStore;
import online.yudream.base.plugin.mcnews.infrastructure.NewsCacheStore;
import online.yudream.base.plugin.mcnews.infrastructure.launcher.NewsYmclContributionProvider;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import org.junit.jupiter.api.Test;

class NewsYmclContributionProviderTest {
	@Test
	@SuppressWarnings("unchecked")
	void usesExistingNewsWithPermissionAndSafeMemberFields() {
		var store = new McNewsStore(new InMemoryDocumentStore());
		new NewsCacheStore(store).write(List.of(new NewsArticle("news-id", "src", "官网", "新闻标题", "摘要", "AI 正文", "News", "https://example.com/news", "", 100, 200, 300, "pushed")), List.of());
		var provider = new NewsYmclContributionProvider(new NewsFeedService(store));
		for (var context : List.of(new YmclDataContext(1, 4, null, Map.of(), List.of("*")), new YmclDataContext(1, 4, 7L), new YmclDataContext(1, 4, 7L, Map.of(), List.of("plugin:mc-news:manage")))) {
			assertEquals(0L, ((Map<?, ?>) provider.fetchData("news", context)).get("total"));
		}
		for (String permission : List.of("plugin:mc-news:use", "plugin:mc-news:*", "*")) {
			var context = new YmclDataContext(1, 4, 7L, Map.of(), List.of(permission));
			var page = (Map<String, Object>) provider.fetchData("news", context);
			assertEquals(1L, page.get("total"));
			var row = ((List<Map<String, Object>>) page.get("records")).getFirst();
			assertEquals(Set.of("id", "title", "summary", "body", "url", "cover", "source", "publishedAt"), row.keySet());
			assertEquals("AI 正文", row.get("body"));
			assertEquals("100", row.get("publishedAt"));
			assertEquals(0L, ((Map<?, ?>) provider.fetchData("unknown", context)).get("total"));
		}
		assertEquals(List.of(), ((Map<?, ?>) provider.fetchData("news", new YmclDataContext(2, 1, 7L, Map.of(), List.of("*")))).get("records"));
	}
}
