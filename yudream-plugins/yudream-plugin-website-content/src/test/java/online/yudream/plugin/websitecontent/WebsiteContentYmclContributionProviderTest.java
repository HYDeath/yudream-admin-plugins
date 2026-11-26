package online.yudream.plugin.websitecontent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import online.yudream.plugin.websitecontent.infrastructure.launcher.WebsiteContentYmclContributionProvider;
import org.junit.jupiter.api.Test;

class WebsiteContentYmclContributionProviderTest {
	private static final long NOW = 1_000_000L;

	private static WebsiteContentYmclContributionProvider provider(String siteUrl) {
		List<?> lotteries = List.of(
				Map.of("id", "a", "title", "进行中活动", "description", "说明", "start_time", NOW - 10, "end_time", NOW + 10,
						"drawn", false, "entryCount", 3, "prizes", List.of(Map.of("tier_label", "一等", "prize_name", "余额 17"))),
				Map.of("id", "b", "title", "已开奖活动", "description", "", "start_time", NOW - 20, "end_time", NOW - 5,
						"drawn", true, "entryCount", 1, "prizes", List.of()),
				Map.of("id", "c", "title", "未开始活动", "description", "", "start_time", NOW + 50, "end_time", NOW + 90,
						"drawn", false, "entryCount", 0, "prizes", List.of()));
		List<Map<String, Object>> news = List.of(Map.of("id", "2", "title", "公告", "content", "# 标题\n正文", "date", "2026-02-25",
				"is_pinned", "1", "tag_color", "#ef4444"));
		List<Map<String, Object>> logs = List.of(Map.of("id", "45", "version", "S70", "title", "大更新", "summary", "摘要",
				"items_json", "[{\"type\":\"调整\",\"text\":\"启动器联动\"}]", "log_date", "2026-11-01"),
				Map.of("id", "46", "version", "S71", "title", "坏数据", "summary", "", "items_json", "not json", "log_date", "2026-11-02"));
		return new WebsiteContentYmclContributionProvider("website-content", () -> lotteries, () -> news, () -> logs,
				() -> siteUrl, () -> NOW);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> records(Object envelope) {
		return (List<Map<String, Object>>) ((Map<String, Object>) envelope).get("records");
	}

	@Test
	void declaresActivityAnnouncementAndChangelogSources() {
		assertEquals(List.of("activities", "announcements", "changelogs"),
				provider("").dataSources().stream().map(source -> source.sourceCode()).toList());
	}

	@Test
	void contributesPublicChangelogPage() {
		var page = provider("").pages().getFirst();
		assertEquals("changelogs", page.id());
		assertEquals("changelog", page.renderer());
		assertEquals("website-content.changelogs", page.dataSource());
		assertEquals(null, page.requiredPermission());
		var row = records(provider("").fetchData("changelogs", new YmclDataContext(1, 1, null))).getFirst();
		assertEquals("S70", row.get("version"));
		assertEquals("2026-11-01", row.get("date"));
	}

	@Test
	void activitiesCarryStatusPrizesAndSiteLinks() {
		var rows = records(provider("https://site.example/").fetchData("activities", new YmclDataContext(1, 10, null)));
		assertEquals(List.of("进行中", "已开奖", "即将开始"), rows.stream().map(row -> row.get("status")).toList());
		assertTrue(String.valueOf(rows.get(0).get("body")).contains("一等 · 余额 17"));
		assertEquals("https://site.example/lottery?id=a", rows.get(0).get("url"));
	}

	@Test
	void withoutSiteUrlItemsHaveNoOpenAction() {
		Object envelope = provider("").fetchData("announcements", new YmclDataContext(1, 10, null));
		assertEquals(List.of(), ((Map<?, ?>) envelope).get("itemActions"));
		assertEquals("", records(envelope).get(0).get("url"));
		assertEquals(true, records(envelope).get(0).get("pinned"));
	}

	@Test
	void changelogsTolerateMalformedItemsAndPaginate() {
		var first = records(provider("").fetchData("changelogs", new YmclDataContext(1, 1, null)));
		assertEquals(1, first.size());
		assertTrue(String.valueOf(first.get(0).get("body")).contains("[调整] 启动器联动"));
		var second = records(provider("").fetchData("changelogs", new YmclDataContext(2, 1, null)));
		assertEquals("S71 坏数据", second.get(0).get("title"));
		assertEquals(List.of(), records(provider("").fetchData("changelogs", new YmclDataContext(9, 1, null))));
		assertEquals(List.of(), records(provider("").fetchData("unknown", new YmclDataContext(1, 10, null))));
	}
}
