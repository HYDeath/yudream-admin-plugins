package online.yudream.base.plugin.ymclcontent.domain;

import java.util.List;
import java.util.Locale;

/**
 * 域公告的二级分类白名单。
 *
 * 与 kind 是两回事：kind 仍是路由段（guides/updates/online），分类只是展示维度。
 * 后端不校验枚举——运营可以填自定义 id，未知 id 原样下发，启动器回退显示 id 本身。
 * 与启动器 helpers/ymcl-content.ts 的 YMCL_CONTENT_CATEGORIES 同序同标签，两侧各维护一份。
 */
public final class ContentCategories {

    public static final String NOTICE = "notice";
    public static final String EVENT = "event";
    public static final String MAINTENANCE = "maintenance";
    public static final String RULE = "rule";
    public static final String OTHER = "other";

    /** 未分类：空串，与历史数据（无 category 字段）一致。 */
    public static final String UNCATEGORIZED = "";

    public record Entry(String id, String label) {
    }

    private static final List<Entry> ENTRIES = List.of(
            new Entry(NOTICE, "公告"),
            new Entry(EVENT, "活动"),
            new Entry(MAINTENANCE, "维护"),
            new Entry(RULE, "规则"),
            new Entry(OTHER, "其他"));

    private ContentCategories() {
    }

    /** 白名单顺序，分类清单与启动器 tab 都按它排。 */
    public static List<Entry> entries() {
        return ENTRIES;
    }

    /** 归一化：null/空白 → 空串（未分类），其余去空白并转小写。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return UNCATEGORIZED;
        }
        String value = raw.trim();
        return value.isEmpty() ? UNCATEGORIZED : value.toLowerCase(Locale.ROOT);
    }

    /** 展示名：白名单取中文标签，未知 id 原样返回，未分类返回空串。 */
    public static String labelOf(String id) {
        String value = normalize(id);
        if (value.isEmpty()) {
            return UNCATEGORIZED;
        }
        for (Entry entry : ENTRIES) {
            if (entry.id().equals(value)) {
                return entry.label();
            }
        }
        return value;
    }

    /** 排序权重：白名单内按下标，自定义分类排在白名单之后。 */
    public static int orderOf(String id) {
        String value = normalize(id);
        for (int index = 0; index < ENTRIES.size(); index++) {
            if (ENTRIES.get(index).id().equals(value)) {
                return index;
            }
        }
        return ENTRIES.size();
    }

    public static boolean isWhitelisted(String id) {
        String value = normalize(id);
        for (Entry entry : ENTRIES) {
            if (entry.id().equals(value)) {
                return true;
            }
        }
        return false;
    }
}
