package online.yudream.base.plugin.polls.domain;

import java.util.List;
import java.util.Map;

/**
 * 文档存储 Map 值的安全读取工具。
 *
 * <p>宿主文档存储遇到 null 值会抛 NPE，写入前必须把所有 null 归一为具体值；
 * 读取时统一走本类，容忍旧文档缺字段与类型漂移。</p>
 */
public final class DocValues {
    private DocValues() {
    }

    public static String str(Map<String, Object> doc, String key) {
        Object value = doc.get(key);
        return value == null ? null : String.valueOf(value);
    }

    public static String strOr(Map<String, Object> doc, String key, String fallback) {
        String value = str(doc, key);
        return value == null ? fallback : value;
    }

    public static long lng(Map<String, Object> doc, String key) {
        return lngOr(doc, key, 0L);
    }

    public static long lngOr(Map<String, Object> doc, String key, long fallback) {
        Object value = doc.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return fallback;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static int integer(Map<String, Object> doc, String key) {
        return (int) lngOr(doc, key, 0L);
    }

    public static int integerOr(Map<String, Object> doc, String key, int fallback) {
        return (int) lngOr(doc, key, fallback);
    }

    public static boolean bool(Map<String, Object> doc, String key, boolean fallback) {
        Object value = doc.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    public static List<String> stringList(Map<String, Object> doc, String key) {
        Object value = doc.get(key);
        if (value instanceof List<?> list) {
            return list.stream().filter(item -> item != null).map(String::valueOf).toList();
        }
        return List.of();
    }

    public static List<Map<String, Object>> mapList(Map<String, Object> doc, String key) {
        Object value = doc.get(key);
        if (value instanceof List<?> list) {
            return list.stream()
                    .filter(item -> item instanceof Map<?, ?>)
                    .map(item -> {
                        Map<String, Object> mapped = new java.util.LinkedHashMap<>();
                        ((Map<?, ?>) item).forEach((k, v) -> mapped.put(String.valueOf(k), v));
                        return mapped;
                    })
                    .toList();
        }
        return List.of();
    }
}
