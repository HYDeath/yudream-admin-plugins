package online.yudream.base.plugin.ymclcontent.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内容二级分类白名单（仅公告 updates 使用）。
 *
 * 分类不是 kind：kind 是路由段（guides/updates/online）且封闭校验，
 * 分类挂在记录上、可为空（空 = 未分类），运营临时自定义的分类也允许存在，
 * 所以这里只提供「已知分类的中文标签」，不参与入参校验。
 */
public final class ContentCategories {

    public static final String NOTICE = "notice";
    public static final String EVENT = "event";
    public static final String MAINTENANCE = "maintenance";
    public static final String RULE = "rule";
    public static final String OTHER = "other";

    public static final String UNCATEGORIZED_LABEL = "未分类";

    /**
     * 白名单顺序即标签顺序，前端与启动器下拉都按此顺序展示。
     * 用不可修改的 LinkedHashMap 保住顺序：Map.copyOf 不保证迭代顺序。
     */
    private static final Map<String, String> LABELS;

    static {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(NOTICE, "公告");
        labels.put(EVENT, "活动");
        labels.put(MAINTENANCE, "维护");
        labels.put(RULE, "规则");
        labels.put(OTHER, "其他");
        LABELS = Collections.unmodifiableMap(labels);
    }

    private ContentCategories() {
    }

    /** 按白名单顺序返回分类 id。 */
    public static List<String> orderedIds() {
        return List.copyOf(LABELS.keySet());
    }

    public static Map<String, String> labels() {
        return LABELS;
    }

    public static boolean isKnown(String category) {
        return category != null && LABELS.containsKey(category);
    }

    /**
     * 下发用中文标签：空 → 未分类，未知自定义分类回显 id 本身，
     * 保证启动器任何情况下都有可显示文本。
     */
    public static String labelOf(String category) {
        if (category == null || category.isBlank()) {
            return UNCATEGORIZED_LABEL;
        }
        return LABELS.getOrDefault(category, category);
    }
}
