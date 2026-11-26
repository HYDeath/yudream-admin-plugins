package online.yudream.base.plugin.mcguild.domain.valobj;

import java.util.Locale;

/**
 * 公会在本站的语义角色。
 *
 * <p>PlayerGuild 的 {@code rank} 字段是服务端可配置的字符串（默认 owner / admin / member 一系，
 * 不同服务器会改成中文或自定义词），因此判定权限只认「归一化后的语义角色」，
 * 不直接比较游戏内 rank 原文。术语（会长/副会长/成员……）只用于展示，可在后台改。</p>
 */
public enum GuildRole {

    /** 会长：整个公会的最高权限，含转移归属。 */
    LEADER(3),
    /** 副会长 / 管理员：可以改公会 LOGO 与资料。 */
    OFFICER(2),
    /** 普通成员：只能改本公会 LOGO 等自助内容。 */
    MEMBER(1),
    /** 不在该公会（含未绑定游戏角色的访客）。 */
    NONE(0);

    private final int weight;

    GuildRole(int weight) {
        this.weight = weight;
    }

    public int weight() {
        return weight;
    }

    /** 是否至少是该角色（含自身）。 */
    public boolean atLeast(GuildRole other) {
        return other != null && weight >= other.weight;
    }

    /**
     * 归一化游戏内 rank 原文。空值一律 {@link #NONE}；大小写与首尾空白不敏感。
     *
     * @param rank         PlayerGuild 的原始 rank
     * @param leaderRank   配置里被当作「会长」的 rank 词表
     * @param officerRanks 配置里被当作「副会长」的 rank 词表
     */
    public static GuildRole fromRank(String rank, Iterable<String> leaderRank, Iterable<String> officerRanks) {
        String normalized = normalize(rank);
        if (normalized.isEmpty()) {
            return NONE;
        }
        if (matches(normalized, leaderRank)) {
            return LEADER;
        }
        if (matches(normalized, officerRanks)) {
            return OFFICER;
        }
        return MEMBER;
    }

    private static boolean matches(String normalized, Iterable<String> candidates) {
        if (candidates == null) {
            return false;
        }
        for (String candidate : candidates) {
            if (normalize(candidate).equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    /** 归一化术语：去空白、转小写。中文不受影响，英文/拼音统一大小写。 */
    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
