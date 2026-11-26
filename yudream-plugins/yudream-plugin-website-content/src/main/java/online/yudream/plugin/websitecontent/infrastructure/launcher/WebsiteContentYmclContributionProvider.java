package online.yudream.plugin.websitecontent.infrastructure.launcher;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import online.yudream.base.plugin.ymcl.api.YmclContributionProvider;
import online.yudream.base.plugin.ymcl.api.YmclDataContext;
import online.yudream.base.plugin.ymcl.api.YmclDataSourceDescriptor;
import online.yudream.base.plugin.ymcl.api.YmclPageDescriptor;

/**
 * Publishes the official site's public activities (lotteries), announcements and changelogs to the
 * YMCL launcher home. Only content that the website already shows to anonymous visitors is exposed.
 */
public final class WebsiteContentYmclContributionProvider implements YmclContributionProvider {
	public static final String ACTIVITIES = "activities";
	public static final String ANNOUNCEMENTS = "announcements";
	public static final String CHANGELOGS = "changelogs";
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final int SUMMARY_LENGTH = 120;

	private final String providerCode;
	private final Supplier<List<?>> lotteries;
	private final Supplier<List<Map<String, Object>>> news;
	private final Supplier<List<Map<String, Object>>> changelogs;
	private final Supplier<String> siteUrl;
	private final LongSupplier clock;

	public WebsiteContentYmclContributionProvider(String providerCode, Supplier<List<?>> lotteries,
			Supplier<List<Map<String, Object>>> news, Supplier<List<Map<String, Object>>> changelogs,
			Supplier<String> siteUrl, LongSupplier clock) {
		this.providerCode = providerCode;
		this.lotteries = lotteries;
		this.news = news;
		this.changelogs = changelogs;
		this.siteUrl = siteUrl;
		this.clock = clock;
	}

	@Override
	public String providerCode() {
		return providerCode;
	}

	@Override
	public List<YmclPageDescriptor> pages() {
		return List.of(new YmclPageDescriptor(CHANGELOGS, "changelog", "更新日志", "i-ri:history-line",
				providerCode + "." + CHANGELOGS, 40, null, Map.of(), null));
	}

	@Override
	public List<YmclDataSourceDescriptor> dataSources() {
		return List.of(new YmclDataSourceDescriptor(ACTIVITIES, "活动", 1, 60),
				new YmclDataSourceDescriptor(ANNOUNCEMENTS, "公告", 1, 120),
				new YmclDataSourceDescriptor(CHANGELOGS, "更新", 1, 300));
	}

	@Override
	public Object fetchData(String sourceCode, YmclDataContext context) {
		List<Map<String, Object>> rows = switch (sourceCode) {
			case ACTIVITIES -> lotteries.get().stream().map(this::activity).toList();
			case ANNOUNCEMENTS -> news.get().stream().map(this::announcement).toList();
			case CHANGELOGS -> changelogs.get().stream().map(WebsiteContentYmclContributionProvider::changelog).toList();
			default -> List.of();
		};
		int size = Math.max(1, Math.min(50, context.pageSize()));
		long from = (long) (Math.max(1, context.page()) - 1) * size;
		List<Map<String, Object>> page = from >= rows.size() ? List.of()
				: rows.subList((int) from, (int) Math.min(rows.size(), from + size));
		return envelope(page, rows.size(), !base().isEmpty());
	}

	private Map<String, Object> activity(Object source) {
		Map<String, Object> lottery = JSON.convertValue(source, new TypeReference<Map<String, Object>>() {});
		long start = number(lottery.get("start_time"));
		long end = number(lottery.get("end_time"));
		boolean drawn = Boolean.TRUE.equals(lottery.get("drawn"));
		long now = clock.getAsLong();
		String status = drawn ? "已开奖" : now < start ? "即将开始" : now >= end ? "已截止" : "进行中";
		List<String> prizes = new ArrayList<>();
		if (lottery.get("prizes") instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> prize) prizes.add(text(prize.get("tier_label")) + " · " + text(prize.get("prize_name")));
			}
		}
		String description = text(lottery.get("description"));
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", text(lottery.get("id")));
		row.put("title", text(lottery.get("title")));
		row.put("summary", status + (description.isEmpty() ? "" : " · " + shorten(description)));
		row.put("body", description + (prizes.isEmpty() ? "" : "\n\n奖项：\n" + String.join("\n", prizes)));
		row.put("status", status);
		row.put("entryCount", lottery.get("entryCount"));
		row.put("startTime", Long.toString(start));
		row.put("endTime", Long.toString(end));
		row.put("publishedAt", Long.toString(start));
		row.put("url", link("/lottery?id=" + text(lottery.get("id"))));
		return row;
	}

	private Map<String, Object> announcement(Map<String, Object> news) {
		String content = text(news.get("content"));
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", text(news.get("id")));
		row.put("title", text(news.get("title")));
		row.put("summary", shorten(content.replaceAll("[#>*`_\\[\\]]", "").strip()));
		row.put("body", content);
		row.put("pinned", "1".equals(text(news.get("is_pinned"))));
		row.put("tagColor", text(news.get("tag_color")));
		row.put("date", text(news.get("date")));
		row.put("publishedAt", text(news.get("date")));
		row.put("url", link("/news?id=" + text(news.get("id"))));
		return row;
	}

	private static Map<String, Object> changelog(Map<String, Object> log) {
		StringBuilder body = new StringBuilder(text(log.get("summary")));
		for (Map<String, Object> item : changelogItems(text(log.get("items_json")))) {
			body.append("\n· [").append(text(item.get("type"))).append("] ").append(text(item.get("text")));
		}
		Map<String, Object> row = new LinkedHashMap<>();
		String version = text(log.get("version"));
		row.put("id", text(log.get("id")));
		row.put("title", (version.isEmpty() ? "" : version + " ") + text(log.get("title")));
		row.put("version", version);
		row.put("summary", shorten(text(log.get("summary"))));
		row.put("body", body.toString().strip());
		row.put("date", text(log.get("log_date")));
		row.put("pinned", "1".equals(text(log.get("is_pinned"))));
		row.put("tagColor", text(log.get("tag_color")));
		row.put("publishedAt", text(log.get("log_date")));
		row.put("url", "");
		return row;
	}

	private static List<Map<String, Object>> changelogItems(String json) {
		if (json.isBlank()) return List.of();
		try {
			return JSON.readValue(json, new TypeReference<>() {});
		} catch (Exception malformed) {
			return List.of();
		}
	}

	private String base() {
		String url = siteUrl.get();
		return url == null ? "" : url.strip().replaceAll("/+$", "");
	}

	private String link(String path) {
		String base = base();
		return base.isEmpty() ? "" : base + path;
	}

	private static Map<String, Object> envelope(List<Map<String, Object>> records, long total, boolean linkable) {
		return Map.of("schemaVersion", 1, "records", records, "total", total, "actions", List.of(),
				"itemActions", linkable ? List.of(Map.of("code", "open-site", "title", "在官网查看", "kind", "client:open-url",
						"primary", true, "params", Map.of("url", "{{item.url}}"))) : List.of());
	}

	private static String text(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static long number(Object value) {
		if (value instanceof Number number) return number.longValue();
		try {
			return Long.parseLong(text(value));
		} catch (NumberFormatException error) {
			return 0;
		}
	}

	private static String shorten(String value) {
		String flat = value.replaceAll("\\s+", " ").strip();
		return flat.length() <= SUMMARY_LENGTH ? flat : flat.substring(0, SUMMARY_LENGTH) + "…";
	}
}
