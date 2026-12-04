package online.yudream.plugin.qqrobot.application.service;

import java.time.ZonedDateTime;
import java.util.BitSet;
import java.util.Locale;
import java.util.Map;

/**
 * 五段式 cron（分 时 日 月 周），与 DBot / crontab 相同写法。
 *
 * <p>支持 {@code *}、数字、逗号列表、{@code a-b} 区间和 {@code /n} 步长，以及
 * {@code @hourly}/{@code @daily}/{@code @weekly}/{@code @monthly} 简写。周字段 0 和 7 都表示周日。
 * 日与周同时受限时按 crontab 规则取并集。</p>
 */
public final class CronExpression {
    private static final Map<String, String> MACROS = Map.of(
            "@hourly", "0 * * * *",
            "@daily", "0 0 * * *",
            "@midnight", "0 0 * * *",
            "@weekly", "0 0 * * 0",
            "@monthly", "0 0 1 * *");

    private final String source;
    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet days;
    private final BitSet months;
    private final BitSet weekdays;
    private final boolean dayRestricted;
    private final boolean weekdayRestricted;

    private CronExpression(String source, String[] parts) {
        this.source = source;
        minutes = field(parts[0], 0, 59, "分钟");
        hours = field(parts[1], 0, 23, "小时");
        days = field(parts[2], 1, 31, "日期");
        months = field(parts[3], 1, 12, "月份");
        BitSet week = field(parts[4], 0, 7, "星期");
        if (week.get(7)) {
            week.set(0);
            week.clear(7);
        }
        weekdays = week;
        dayRestricted = !parts[2].equals("*");
        weekdayRestricted = !parts[4].equals("*");
    }

    public static CronExpression parse(String expression) {
        String value = expression == null ? "" : expression.strip().toLowerCase(Locale.ROOT);
        value = MACROS.getOrDefault(value, value);
        String[] parts = value.split("\\s+");
        if (parts.length != 5) {
            throw QqRobotException.badRequest("定时表达式需要 5 段：分 时 日 月 周，例如 0 20 * * *");
        }
        return new CronExpression(value, parts);
    }

    public boolean matches(ZonedDateTime time) {
        if (!minutes.get(time.getMinute()) || !hours.get(time.getHour()) || !months.get(time.getMonthValue())) {
            return false;
        }
        boolean day = days.get(time.getDayOfMonth());
        boolean week = weekdays.get(time.getDayOfWeek().getValue() % 7);
        if (dayRestricted && weekdayRestricted) {
            return day || week;
        }
        return day && week;
    }

    /** 下一次触发时间（按分钟逐步推进，最多看一年），用于界面展示。 */
    public ZonedDateTime next(ZonedDateTime after) {
        ZonedDateTime cursor = after.withSecond(0).withNano(0).plusMinutes(1);
        for (int step = 0; step < 366 * 24 * 60; step++) {
            if (matches(cursor)) {
                return cursor;
            }
            cursor = cursor.plusMinutes(1);
        }
        return null;
    }

    public String source() {
        return source;
    }

    private static BitSet field(String text, int min, int max, String label) {
        BitSet bits = new BitSet(max + 1);
        for (String item : text.split(",")) {
            if (item.isEmpty()) {
                throw invalid(label, text);
            }
            int step = 1;
            String range = item;
            int slash = item.indexOf('/');
            if (slash >= 0) {
                step = number(item.substring(slash + 1), 1, max, label, text);
                range = item.substring(0, slash);
            }
            int from;
            int to;
            if (range.equals("*")) {
                from = min;
                to = max;
            } else if (range.contains("-")) {
                String[] bounds = range.split("-", 2);
                from = number(bounds[0], min, max, label, text);
                to = number(bounds[1], min, max, label, text);
                if (from > to) {
                    throw invalid(label, text);
                }
            } else {
                from = number(range, min, max, label, text);
                to = slash >= 0 ? max : from;
            }
            for (int value = from; value <= to; value += step) {
                bits.set(value);
            }
        }
        return bits;
    }

    private static int number(String value, int min, int max, String label, String text) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < min || parsed > max) {
                throw invalid(label, text);
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw invalid(label, text);
        }
    }

    private static QqRobotException invalid(String label, String text) {
        return QqRobotException.badRequest("定时表达式的" + label + "字段无效：" + text);
    }
}
