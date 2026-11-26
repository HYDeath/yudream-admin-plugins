package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** 群禁言指令的等级与随机时长区间，单位为秒，包含两个端点。 */
public record MuteLevel(int level, int minSeconds, int maxSeconds) {
    public static final int MAX_SECONDS = 30 * 24 * 60 * 60;

    public MuteLevel {
        if (level < 1 || level > 10) throw new IllegalArgumentException("禁言等级需在 1-10 之间");
        if (minSeconds < 1 || maxSeconds < minSeconds || maxSeconds > MAX_SECONDS) {
            throw new IllegalArgumentException("禁言范围需满足 1 ≤ 最短秒数 ≤ 最长秒数 ≤ 2592000（30 天）");
        }
    }

    public long randomSeconds() {
        return ThreadLocalRandom.current().nextLong(minSeconds, maxSeconds + 1);
    }

    public static List<MuteLevel> defaults() {
        return List.of(new MuteLevel(1, 60, 600), new MuteLevel(2, 600, 3600), new MuteLevel(3, 3600, 86400));
    }
}
