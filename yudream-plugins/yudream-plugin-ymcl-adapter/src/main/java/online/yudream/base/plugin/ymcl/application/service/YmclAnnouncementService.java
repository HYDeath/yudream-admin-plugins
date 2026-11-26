package online.yudream.base.plugin.ymcl.application.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** 域公告列表；草稿只在管理面读取，成员数据源只提供已发布公告。 */
public final class YmclAnnouncementService {
	private static final String COLLECTION = "ymcl_announcements";
	private final PluginDocumentStore documents;
	private final YmclEventBus events;

	public YmclAnnouncementService(PluginDocumentStore documents, YmclEventBus events) {
		this.documents = documents;
		this.events = events;
	}

	public Map<String, Object> page(int page, int size, boolean publishedOnly, String keyword) {
		String query = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
		List<Map<String, Object>> filtered = new ArrayList<>();
		for (int batch = 1; ; batch++) {
			List<Map<String, Object>> rows = documents.findAll(COLLECTION, batch, 200);
			for (Map<String, Object> row : rows) {
				if (publishedOnly && !Boolean.TRUE.equals(row.get("published"))) continue;
				if (!query.isEmpty() && !(text(row, "title") + " " + text(row, "summary")).toLowerCase(Locale.ROOT).contains(query)) continue;
				filtered.add(view(row));
			}
			if (rows.size() < 200) break;
		}
		filtered.sort(Comparator.<Map<String, Object>, Boolean>comparing(row -> Boolean.TRUE.equals(row.get("pinned"))).reversed()
				.thenComparing(Comparator.comparingLong((Map<String, Object> row) -> timestamp(row, "publishedAt")).reversed())
				.thenComparing(Comparator.comparingLong((Map<String, Object> row) -> timestamp(row, "updatedAt")).reversed())
				.thenComparing(row -> text(row, "id")));
		int limit = Math.max(1, Math.min(size, 50));
		int from = (int) Math.min((long) (Math.max(1, page) - 1) * limit, filtered.size());
		return Map.of("records", filtered.subList(from, Math.min(from + limit, filtered.size())), "total", filtered.size());
	}

	public Map<String, Object> save(String id, Map<String, Object> input) {
		if (input == null) throw new IllegalArgumentException("请求体必须是公告 JSON");
		Map<String, Object> previous = id == null ? Map.of() : documents.findById(COLLECTION, id)
				.orElseThrow(() -> new IllegalArgumentException("公告不存在或已删除"));
		String title = bounded(input, "title", 120, true);
		String body = bounded(input, "body", 30000, true);
		String summary = bounded(input, "summary", 500, false);
		boolean published = Boolean.TRUE.equals(input.get("published"));
		String now = Long.toString(System.currentTimeMillis());
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", id == null ? UUID.randomUUID().toString() : id);
		row.put("title", title);
		row.put("summary", summary);
		row.put("body", body);
		row.put("published", published);
		row.put("pinned", Boolean.TRUE.equals(input.get("pinned")));
		row.put("publishedAt", published ? (text(previous, "publishedAt").isEmpty() ? now : text(previous, "publishedAt")) : text(previous, "publishedAt"));
		row.put("updatedAt", now);
		documents.save(COLLECTION, text(row, "id"), row);
		events.publish(YmclEventBus.TYPE_MANIFEST_UPDATED, Map.of("reason", "announcements"));
		return view(row);
	}

	public void delete(String id) {
		if (documents.findById(COLLECTION, id).isEmpty()) throw new IllegalArgumentException("公告不存在或已删除");
		documents.delete(COLLECTION, id);
		events.publish(YmclEventBus.TYPE_MANIFEST_UPDATED, Map.of("reason", "announcements"));
	}

	private static Map<String, Object> view(Map<String, Object> row) {
		Map<String, Object> result = new LinkedHashMap<>();
		for (String key : List.of("id", "title", "summary", "body", "publishedAt", "updatedAt")) result.put(key, text(row, key));
		result.put("published", Boolean.TRUE.equals(row.get("published")));
		result.put("pinned", Boolean.TRUE.equals(row.get("pinned")));
		return result;
	}

	private static String bounded(Map<String, Object> input, String key, int limit, boolean required) {
		String value = text(input, key).trim();
		if ((required && value.isEmpty()) || value.length() > limit) throw new IllegalArgumentException("公告标题或正文为空，或内容超过长度限制");
		return value;
	}

	private static String text(Map<String, Object> row, String key) {
		return row.get(key) instanceof String value ? value : "";
	}

	private static long timestamp(Map<String, Object> row, String key) {
		try { return Long.parseLong(text(row, key)); }
		catch (NumberFormatException ignored) { return 0; }
	}
}
