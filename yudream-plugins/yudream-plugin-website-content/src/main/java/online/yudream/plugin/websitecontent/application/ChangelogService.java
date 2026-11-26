package online.yudream.plugin.websitecontent.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import online.yudream.plugin.websitecontent.domain.ContentException;
import online.yudream.plugin.websitecontent.domain.ContentKind;
import online.yudream.plugin.websitecontent.infrastructure.ContentRepository;

/**
 * Authoring for site changelogs. Entries are drafts until published; drafts never appear on the
 * public site or the launcher. Legacy entries without a status are treated as published.
 */
public final class ChangelogService {
	public static final String DRAFT = "draft";
	public static final String PUBLISHED = "published";
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final DateTimeFormatter CREATED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final ContentRepository repository;
	private final Supplier<LocalDateTime> clock;

	public ChangelogService(ContentRepository repository, Supplier<LocalDateTime> clock) {
		this.repository = repository;
		this.clock = clock;
	}

	public static boolean isPublished(Map<String, Object> record) {
		return !DRAFT.equals(record.get("status"));
	}

	public synchronized List<Map<String, Object>> list() {
		return repository.all(ContentKind.CHANGELOGS).stream().map(ChangelogService::view)
				.sorted(ContentKind.CHANGELOGS.publicOrder()).toList();
	}

	public synchronized Map<String, Object> create(String body) {
		Map<String, Object> record = validated(parse(body));
		List<Map<String, Object>> all = repository.all(ContentKind.CHANGELOGS);
		String id = nextId(all);
		record.put("id", id);
		record.put("sort_order", maxSortOrder(all) + 1);
		record.put("created_at", clock.get().format(CREATED));
		record.put("status", DRAFT);
		repository.insertPrechecked(ContentKind.CHANGELOGS, id, record);
		return view(record);
	}

	public synchronized Map<String, Object> update(String id, String body) {
		Map<String, Object> current = require(id);
		Map<String, Object> record = new LinkedHashMap<>(current);
		record.putAll(validated(parse(body)));
		repository.insertPrechecked(ContentKind.CHANGELOGS, id, record);
		return view(record);
	}

	public synchronized Map<String, Object> setPublished(String id, boolean published) {
		Map<String, Object> record = new LinkedHashMap<>(require(id));
		record.put("status", published ? PUBLISHED : DRAFT);
		repository.insertPrechecked(ContentKind.CHANGELOGS, id, record);
		return view(record);
	}

	public synchronized void delete(String id) {
		require(id);
		repository.delete(ContentKind.CHANGELOGS, id);
	}

	private Map<String, Object> require(String id) {
		if (id == null || !id.matches("[0-9]{1,18}")) throw new ContentException(400, "INVALID_ID", "更新日志编号无效");
		return repository.find(ContentKind.CHANGELOGS, id)
				.orElseThrow(() -> new ContentException(404, "NOT_FOUND", "更新日志不存在"));
	}

	private static Map<String, Object> view(Map<String, Object> record) {
		Map<String, Object> view = ContentKind.CHANGELOGS.project(record, false);
		view.put("status", isPublished(record) ? PUBLISHED : DRAFT);
		return view;
	}

	private static JsonNode parse(String body) {
		try {
			JsonNode node = JSON.readTree(body == null ? "" : body);
			if (node == null || !node.isObject()) throw new ContentException(400, "INVALID_BODY", "提交内容格式错误");
			return node;
		} catch (ContentException error) {
			throw error;
		} catch (Exception error) {
			throw new ContentException(400, "INVALID_BODY", "提交内容格式错误");
		}
	}

	static Map<String, Object> validated(JsonNode node) {
		Map<String, Object> record = new LinkedHashMap<>();
		String version = text(node, "version", 0, 32);
		String title = text(node, "title", 1, 120);
		String summary = text(node, "summary", 0, 500);
		String date = text(node, "log_date", 10, 10);
		try {
			LocalDate.parse(date);
		} catch (DateTimeParseException error) {
			throw new ContentException(400, "INVALID_DATE", "日期需为 yyyy-MM-dd");
		}
		String color = text(node, "tag_color", 0, 7);
		if (!color.isEmpty() && !color.matches("#[0-9a-fA-F]{6}")) {
			throw new ContentException(400, "INVALID_COLOR", "标签颜色需为 #RRGGBB");
		}
		JsonNode items = node.path("items");
		if (!items.isMissingNode() && !items.isArray()) throw new ContentException(400, "INVALID_ITEMS", "条目需为数组");
		if (items.size() > 100) throw new ContentException(400, "INVALID_ITEMS", "条目最多 100 条");
		List<Map<String, String>> list = new ArrayList<>();
		for (JsonNode item : items) {
			if (!item.isObject()) throw new ContentException(400, "INVALID_ITEMS", "条目格式错误");
			list.add(Map.of("type", text(item, "type", 0, 16), "text", text(item, "text", 1, 500)));
		}
		record.put("version", version);
		record.put("title", title);
		record.put("summary", summary);
		record.put("log_date", date);
		record.put("tag_color", color);
		record.put("is_pinned", node.path("is_pinned").asBoolean(false) ? "1" : "0");
		try {
			record.put("items_json", JSON.writeValueAsString(list));
		} catch (Exception error) {
			throw new ContentException(400, "INVALID_ITEMS", "条目格式错误");
		}
		return record;
	}

	private static String text(JsonNode node, String field, int min, int max) {
		JsonNode value = node.path(field);
		if (!value.isMissingNode() && !value.isNull() && !value.isTextual()) {
			throw new ContentException(400, "INVALID_FIELD", field + " 必须是文本");
		}
		String text = value.isTextual() ? value.asText().strip() : "";
		if (text.length() < min || text.length() > max) {
			throw new ContentException(400, "INVALID_FIELD", field + " 长度需在 " + min + " 到 " + max + " 之间");
		}
		return text;
	}

	private static String nextId(List<Map<String, Object>> all) {
		BigInteger max = BigInteger.ZERO;
		for (Map<String, Object> record : all) {
			String id = String.valueOf(record.get("id"));
			if (id.matches("[0-9]{1,18}")) max = max.max(new BigInteger(id));
		}
		return max.add(BigInteger.ONE).toString();
	}

	private static long maxSortOrder(List<Map<String, Object>> all) {
		long max = 0;
		for (Map<String, Object> record : all) {
			String value = String.valueOf(record.get("sort_order"));
			if (value.matches("[0-9]{1,18}")) max = Math.max(max, Long.parseLong(value));
		}
		return max;
	}
}
