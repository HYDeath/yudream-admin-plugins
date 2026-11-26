package online.yudream.base.plugin.mcguild.domain.aggregate;

import java.util.Locale;

/**
 * 公会成员。以 Minecraft 玩家 UUID 为唯一锚点：玩家改名不影响归属判定，
 * 昵称只作为展示字段。
 *
 * @param uuid         玩家 UUID（32 位无横线或 36 位带横线均可，统一归一化）
 * @param name         玩家名（展示用，可变）
 * @param rank         PlayerGuild 原始 rank 原文
 * @param contribution 个人贡献值
 * @param joinedAt     入会时间（毫秒）
 */
public record GuildMember(
        String uuid,
        String name,
        String rank,
        long contribution,
        long joinedAt
) {

    public GuildMember {
        uuid = normalizeUuid(uuid);
        name = name == null ? "" : name.trim();
        rank = rank == null ? "" : rank.trim();
        if (contribution < 0) {
            contribution = 0;
        }
        if (joinedAt < 0) {
            joinedAt = 0;
        }
    }

    /**
     * UUID 归一化：去掉连字符与大括号，转小写。
     *
     * <p>PlayerGuild 在 YAML / SQL 里可能存带横线的标准形式，也可能存 32 位紧凑形式；
     * 两边都归一化后才能比较，避免同一个玩家被当成两个人（进而绕过权限判定）。</p>
     */
    public static String normalizeUuid(String uuid) {
        if (uuid == null) {
            return "";
        }
        String trimmed = uuid.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(32);
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch == '-' || ch == '{' || ch == '}' || ch == ' ') {
                continue;
            }
            builder.append(Character.toLowerCase(ch));
        }
        return builder.toString();
    }

    public boolean samePlayer(String otherUuid) {
        String normalized = normalizeUuid(otherUuid);
        return !normalized.isEmpty() && normalized.equals(uuid);
    }

    /** 兼容旧数据：入库时字段名与 PlayerGuild 一致，读出来用小写键。 */
    public static String key(String uuid) {
        return normalizeUuid(uuid);
    }

    public GuildMember renamed(String value) {
        return new GuildMember(uuid, value, rank, contribution, joinedAt);
    }

    public String displayName() {
        return name.isEmpty() ? uuid : name;
    }

    public boolean hasRank() {
        return !rank.isEmpty();
    }

    public String normalizedRank() {
        return rank.toLowerCase(Locale.ROOT);
    }
}
