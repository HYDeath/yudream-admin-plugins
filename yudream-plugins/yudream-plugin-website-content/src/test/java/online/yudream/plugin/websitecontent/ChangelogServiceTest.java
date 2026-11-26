package online.yudream.plugin.websitecontent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.websitecontent.application.ChangelogService;
import online.yudream.plugin.websitecontent.application.ContentService;
import online.yudream.plugin.websitecontent.domain.ContentException;
import online.yudream.plugin.websitecontent.domain.ContentKind;
import online.yudream.plugin.websitecontent.domain.ContentSchema;
import online.yudream.plugin.websitecontent.infrastructure.ContentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChangelogServiceTest {
	private final FakeDocumentStore store = new FakeDocumentStore();
	private final ContentRepository repository = new ContentRepository(store);
	private final ChangelogService changelogs = new ChangelogService(repository, () -> LocalDateTime.of(2026, 11, 26, 9, 30));
	private final ContentService content = new ContentService(repository, new ContentSchema());

	private static final String ENTRY = """
			{"version":"S72","title":"启动器焕新","summary":"瑶光天工主题","log_date":"2026-11-26","tag_color":"#2d6663",
			 "is_pinned":true,"items":[{"type":"新增","text":"启动按钮显示更新进度"},{"type":"调整","text":"首页主题"}]}""";

	@BeforeEach
	void legacyEntry() {
		store.seed("changelogs", "45", Map.of("id", "45", "version", "S70", "title", "旧日志", "log_date", "2026-11-01",
				"sort_order", "44", "is_pinned", "0", "items_json", "[]"));
	}

	private List<String> publicTitles() {
		return content.publicList(ContentKind.CHANGELOGS).stream().map(row -> String.valueOf(row.get("title"))).toList();
	}

	@Test
	void newEntryIsDraftUntilPublished() {
		Map<String, Object> created = changelogs.create(ENTRY);
		assertEquals("46", created.get("id"));
		assertEquals("draft", created.get("status"));
		assertEquals(45L, created.get("sort_order"));
		assertEquals("2026-11-26 09:30:00", created.get("created_at"));
		assertEquals(List.of("旧日志"), publicTitles());

		changelogs.setPublished("46", true);
		assertEquals(List.of("启动器焕新", "旧日志"), publicTitles());
		changelogs.setPublished("46", false);
		assertEquals(List.of("旧日志"), publicTitles());
	}

	@Test
	void legacyEntriesWithoutStatusStayPublished() {
		assertEquals("published", changelogs.list().getFirst().get("status"));
	}

	@Test
	void updateKeepsIdentityAndStatus() {
		changelogs.create(ENTRY);
		changelogs.setPublished("46", true);
		Map<String, Object> updated = changelogs.update("46", ENTRY.replace("启动器焕新", "启动器焕新（修订）"));
		assertEquals("published", updated.get("status"));
		assertEquals(45L, updated.get("sort_order"));
		assertTrue(String.valueOf(updated.get("items_json")).contains("启动按钮显示更新进度"));
		assertEquals(List.of("启动器焕新（修订）", "旧日志"), publicTitles());
	}

	@Test
	void deleteRemovesEntry() {
		store.allowDelete = true;
		changelogs.create(ENTRY);
		changelogs.delete("46");
		assertEquals(1, changelogs.list().size());
		assertThrows(ContentException.class, () -> changelogs.delete("46"));
	}

	@Test
	void invalidInputIsRejected() {
		assertThrows(ContentException.class, () -> changelogs.create("{\"title\":\"\",\"log_date\":\"2026-11-26\"}"));
		assertThrows(ContentException.class, () -> changelogs.create("{\"title\":\"x\",\"log_date\":\"2026-13-40\"}"));
		assertThrows(ContentException.class, () -> changelogs.create("{\"title\":\"x\",\"log_date\":\"2026-11-26\",\"tag_color\":\"red\"}"));
		assertThrows(ContentException.class, () -> changelogs.create("{\"title\":\"x\",\"log_date\":\"2026-11-26\",\"items\":[{\"text\":\"\"}]}"));
		assertThrows(ContentException.class, () -> changelogs.create("not json"));
		assertThrows(ContentException.class, () -> changelogs.update("../1", ENTRY));
		assertThrows(ContentException.class, () -> changelogs.update("999", ENTRY));
	}
}
