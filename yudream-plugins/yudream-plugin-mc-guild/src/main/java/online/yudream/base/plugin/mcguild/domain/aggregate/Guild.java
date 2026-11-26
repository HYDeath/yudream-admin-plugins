package online.yudream.base.plugin.mcguild.domain.aggregate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 一个公会的当前快照（来自 PlayerGuild 的数据导出）。
 *
 * <p>本站不写回游戏服：快照整体由游戏侧同步过来，本站只负责展示、排行、以及维护
 * 本站自己的 LOGO。id 使用 PlayerGuild 的公会 id（字符串），避免与宿主 Long ID 混淆。</p>
 *
 * @param guildId      公会 id（PlayerGuild 内部稳定标识）
 * @param name         公会名
 * @param tag          公会标签 / 简称
 * @param leaderUuid   会长 UUID
 * @param leaderName   会长玩家名（展示用）
 * @param level        公会等级
 * @param experience   公会经验
 * @param contribution 公会总贡献
 * @param slogan       公会标语
 * @param logoKey      本站对象存储中的 LOGO 键，没有则为空串
 * @param createdAt    创建时间（毫秒）
 * @param members      成员列表（含会长）
 */
public record Guild(
        String guildId,
        String name,
        String tag,
        String leaderUuid,
        String leaderName,
        int level,
        long experience,
        long contribution,
        String slogan,
        String logoKey,
        long createdAt,
        List<GuildMember> members
) {

    public Guild {
        guildId = blankTo(guildId, "");
        name = blankTo(name, guildId.isEmpty() ? "未命名公会" : guildId);
        tag = blankTo(tag, "");
        // 会长 UUID 与成员 UUID 用同一套归一化规则，否则双写来源不同时会误判「有权限」。
        leaderUuid = GuildMember.normalizeUuid(leaderUuid);
        leaderName = blankTo(leaderName, "");
        if (level < 0) {
            level = 0;
        }
        if (experience < 0) {
            experience = 0;
        }
        if (contribution < 0) {
            contribution = 0;
        }
        slogan = blankTo(slogan, "");
        logoKey = blankTo(logoKey, "");
        if (createdAt < 0) {
            createdAt = 0;
        }
        members = members == null ? List.of() : List.copyOf(members);
    }

    public int memberCount() {
        return members.size();
    }

    /** 会长补位：PlayerGuild 的老板块可能没有 leaderUuid，只有 rank=owner 的成员。 */
    public String effectiveLeaderUuid() {
        if (!leaderUuid.isEmpty()) {
            return leaderUuid;
        }
        for (GuildMember member : members) {
            if (member.samePlayer(member.uuid()) && "owner".equals(member.normalizedRank())) {
                return member.uuid();
            }
        }
        return "";
    }

    public String effectiveLeaderName() {
        String uuid = effectiveLeaderUuid();
        if (!uuid.isEmpty()) {
            for (GuildMember member : members) {
                if (member.samePlayer(uuid) && !member.name().isEmpty()) {
                    return member.name();
                }
            }
        }
        return leaderName;
    }

    /** 按 UUID 找成员；找不到返回 null（调用方据此判定「不是本公会成员」）。 */
    public GuildMember memberOf(String uuid) {
        String normalized = GuildMember.normalizeUuid(uuid);
        if (normalized.isEmpty()) {
            return null;
        }
        for (GuildMember member : members) {
            if (member.samePlayer(normalized)) {
                return member;
            }
        }
        return null;
    }

    public Guild withLogoKey(String key) {
        return new Guild(guildId, name, tag, leaderUuid, leaderName, level, experience, contribution, slogan,
                key, createdAt, members);
    }

    /** 本站 LOGO 是否有内容。 */
    public boolean hasLogo() {
        return !logoKey.isEmpty();
    }

    /** 排行榜口径：等级 / 人数 / 总贡献 / 创建时间，全部稳定降序（并列时按公会 id 升序，保证分页不抖动）。 */
    public static Comparator<Guild> comparator(String sort) {
        Comparator<Guild> primary = switch (normalizeSort(sort)) {
            case "members" -> Comparator.comparingInt(Guild::memberCount).reversed();
            case "contribution" -> Comparator.comparingLong(Guild::contribution).reversed();
            case "created" -> Comparator.comparingLong(Guild::createdAt).reversed();
            default -> Comparator.comparingInt(Guild::level).reversed();
        };
        return primary
                .thenComparing(Comparator.comparingLong(Guild::contribution).reversed())
                .thenComparing(Comparator.comparingInt(Guild::memberCount).reversed())
                .thenComparing(Guild::guildId, Comparator.naturalOrder());
    }

    public static String normalizeSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "level";
        }
        String normalized = sort.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "members", "contribution", "created", "level" -> normalized;
            default -> "level";
        };
    }

    /** 搜索：公会名、标签、会长名任一包含关键字（大小写不敏感）。 */
    public boolean matchesKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        if (name.toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        if (!tag.isEmpty() && tag.toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        return !effectiveLeaderName().isEmpty()
                && effectiveLeaderName().toLowerCase(Locale.ROOT).contains(needle);
    }

    /** 分页切片：page 从 1 开始；越界返回空列表。 */
    public static List<Guild> page(List<Guild> guilds, int page, int size) {
        if (guilds == null || guilds.isEmpty()) {
            return List.of();
        }
        int safeSize = size <= 0 ? 20 : Math.min(size, 200);
        int safePage = page <= 0 ? 1 : page;
        long from = (long) (safePage - 1) * safeSize;
        if (from >= guilds.size()) {
            return List.of();
        }
        int start = (int) from;
        int end = Math.min(start + safeSize, guilds.size());
        return new ArrayList<>(guilds.subList(start, end));
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
