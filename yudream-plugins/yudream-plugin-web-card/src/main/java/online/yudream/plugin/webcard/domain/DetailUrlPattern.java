package online.yudream.plugin.webcard.domain;

import java.util.Comparator;
import java.util.regex.Pattern;

/** A path pattern, independent of the site's exact host allowlist. */
public final class DetailUrlPattern {
    private DetailUrlPattern() { }

    public static Pattern compile(String value) {
        String pattern = value == null ? "" : value.trim();
        if (pattern.isEmpty()) return Pattern.compile("^.*$"); // Legacy site-wide rules.
        if (!pattern.startsWith("/") || pattern.contains("?") || pattern.contains("#") || pattern.contains("://")) {
            throw new IllegalArgumentException("子路径规则必须以 / 开头，且不能包含域名、查询参数或锚点");
        }
        StringBuilder regex = new StringBuilder("^");
        for (int index = 0; index < pattern.length();) {
            char current = pattern.charAt(index);
            if (current == '{') {
                int end = pattern.indexOf('}', index + 1);
                if (end < 0 || !pattern.substring(index + 1, end).matches("[\\p{L}\\p{N}_-]+")) {
                    throw new IllegalArgumentException("子路径占位符格式无效，请使用 {id} 等非空名称");
                }
                regex.append("[^/]+");
                index = end + 1;
            } else if (current == '}') {
                throw new IllegalArgumentException("子路径规则包含未配对的花括号");
            } else if (current == '*') {
                regex.append(".*");
                index++;
            } else {
                regex.append(Pattern.quote(String.valueOf(current)));
                index++;
            }
        }
        return Pattern.compile(regex.append('$').toString());
    }

    public static boolean matches(String pattern, String path) {
        return compile(pattern).matcher(path == null || path.isEmpty() ? "/" : path).matches();
    }

    /** Literal paths win; placeholder names do not affect priority. */
    public static Comparator<String> specificity() {
        return Comparator.comparingInt((String value) -> value.replaceAll("\\{[^}]*}", "").replace("*", "").length())
                .thenComparingInt(value -> -count(value, '*'))
                .thenComparingInt(value -> -count(value, '{'));
    }

    private static int count(String value, char token) {
        return (int) value.chars().filter(character -> character == token).count();
    }
}
