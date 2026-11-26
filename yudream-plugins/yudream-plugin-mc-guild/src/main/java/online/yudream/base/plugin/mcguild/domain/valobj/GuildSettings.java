package online.yudream.base.plugin.mcguild.domain.valobj;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 公会插件的声明式配置，全部可在后台「公会设置」页修改。
 *
 * <p>字段分四组：</p>
 * <ul>
 *   <li>展示：站点标题、列表默认排序；</li>
 *   <li>术语与映射：会长/副会长/成员的展示名，以及游戏内 rank 原文到语义角色的词表；</li>
 *   <li>数据同步：拉取地址（可留空，走手动/接口推送）与同步周期；</li>
 *   <li>自助 LOGO：是否开放、绑定是否需要管理员审核、体积/边长/类型限制与可上传角色。</li>
 * </ul>
 *
 * <p>所有字段都有默认值：旧文档缺键读出来就是默认行为，升级不会因为配置缺字段失败。</p>
 */
public record GuildSettings(
        boolean publicEnabled,
        String siteTitle,
        String defaultSort,
        String leaderTerm,
        String officerTerm,
        String memberTerm,
        String defaultRoleTerm,
        List<String> leaderRanks,
        List<String> officerRanks,
        String sourceUrl,
        int syncIntervalMinutes,
        boolean logoUploadEnabled,
        boolean bindingApprovalRequired,
        int logoMaxBytes,
        int logoMaxPixels,
        List<String> logoAllowedTypes,
        List<String> logoUploadRoles
) {

    public static final String SORT_LEVEL = "level";
    public static final String SORT_MEMBERS = "members";
    public static final String SORT_CONTRIBUTION = "contribution";
    public static final String SORT_CREATED = "created";

    private static final List<String> SORTS = List.of(SORT_LEVEL, SORT_MEMBERS, SORT_CONTRIBUTION, SORT_CREATED);

    /** PlayerGuild 默认 rank 词表（owner/admin/member），同时兼容中文服务器常用的写法。 */
    private static final List<String> DEFAULT_LEADER_RANKS = List.of("owner", "leader", "leader_guild", "会长");
    private static final List<String> DEFAULT_OFFICER_RANKS = List.of("admin", "officer", "vice", "vice_leader",
            "deputy", "副会长", "管理员");
    private static final List<String> DEFAULT_UPLOAD_ROLES = List.of(GuildRole.LEADER.name(),
            GuildRole.OFFICER.name(), GuildRole.MEMBER.name());

    public GuildSettings {
        siteTitle = blankTo(siteTitle, "服务器公会");
        defaultSort = normalizeSort(defaultSort);
        leaderTerm = blankTo(leaderTerm, "会长");
        officerTerm = blankTo(officerTerm, "副会长");
        memberTerm = blankTo(memberTerm, "成员");
        defaultRoleTerm = blankTo(defaultRoleTerm, "成员");
        leaderRanks = normalizeRanks(leaderRanks, DEFAULT_LEADER_RANKS);
        officerRanks = normalizeRanks(officerRanks, DEFAULT_OFFICER_RANKS);
        sourceUrl = sourceUrl == null ? "" : sourceUrl.trim();
        if (syncIntervalMinutes < 0) {
            syncIntervalMinutes = 0;
        }
        if (logoMaxBytes <= 0) {
            logoMaxBytes = LogoRules.DEFAULT_MAX_BYTES;
        }
        if (logoMaxPixels <= 0) {
            logoMaxPixels = LogoRules.DEFAULT_MAX_PIXELS;
        }
        logoAllowedTypes = normalizeTypes(logoAllowedTypes);
        logoUploadRoles = normalizeRoles(logoUploadRoles);
    }

    public static GuildSettings defaults() {
        return new GuildSettings(true, "服务器公会", SORT_LEVEL, "会长", "副会长", "成员", "成员",
                DEFAULT_LEADER_RANKS, DEFAULT_OFFICER_RANKS, "", 15, true, true,
                LogoRules.DEFAULT_MAX_BYTES, LogoRules.DEFAULT_MAX_PIXELS,
                List.of(LogoRules.PNG, LogoRules.JPEG, LogoRules.WEBP), DEFAULT_UPLOAD_ROLES);
    }

    public LogoRules logoRules() {
        return new LogoRules(logoMaxBytes, logoMaxPixels, LogoRules.DEFAULT_MAX_PIXEL_COUNT, logoAllowedTypes);
    }

    /** 游戏内 rank 原文 → 语义角色。 */
    public GuildRole roleOf(String rank) {
        return GuildRole.fromRank(rank, leaderRanks, officerRanks);
    }

    /** 某语义角色是否允许自助上传 LOGO。 */
    public boolean canUploadLogo(GuildRole role) {
        return role != null && logoUploadRoles.contains(role.name());
    }

    /** 语义角色的展示术语。 */
    public String termOf(GuildRole role) {
        if (role == null) {
            return defaultRoleTerm;
        }
        return switch (role) {
            case LEADER -> leaderTerm;
            case OFFICER -> officerTerm;
            case MEMBER -> memberTerm;
            case NONE -> defaultRoleTerm;
        };
    }

    /** 规范化排序字段；未知值回退等级。 */
    public static String normalizeSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return SORT_LEVEL;
        }
        String normalized = sort.trim().toLowerCase(Locale.ROOT);
        return SORTS.contains(normalized) ? normalized : SORT_LEVEL;
    }

    /** 术语表：语义角色 → 展示名，前端列头与筛选直接消费。 */
    public Map<String, String> terms() {
        Map<String, String> terms = new LinkedHashMap<>();
        terms.put(GuildRole.LEADER.name(), leaderTerm);
        terms.put(GuildRole.OFFICER.name(), officerTerm);
        terms.put(GuildRole.MEMBER.name(), memberTerm);
        terms.put("NONE", defaultRoleTerm);
        return terms;
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static List<String> normalizeRanks(List<String> ranks, List<String> fallback) {
        if (ranks == null || ranks.isEmpty()) {
            return fallback;
        }
        List<String> normalized = ranks.stream()
                .filter(rank -> rank != null && !rank.isBlank())
                .map(rank -> rank.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        return normalized.isEmpty() ? fallback : normalized;
    }

    private static List<String> normalizeTypes(List<String> types) {
        if (types == null || types.isEmpty()) {
            return List.of(LogoRules.PNG, LogoRules.JPEG, LogoRules.WEBP);
        }
        List<String> normalized = types.stream()
                .filter(type -> type != null && !type.isBlank())
                .map(type -> type.trim().toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        return normalized.isEmpty() ? List.of(LogoRules.PNG, LogoRules.JPEG) : normalized;
    }

    private static List<String> normalizeRoles(List<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return DEFAULT_UPLOAD_ROLES;
        }
        List<String> normalized = roles.stream()
                .filter(role -> role != null && !role.isBlank())
                .map(role -> role.trim().toUpperCase(Locale.ROOT))
                .filter(GuildSettings::isRoleName)
                .distinct()
                .toList();
        return normalized.isEmpty() ? DEFAULT_UPLOAD_ROLES : normalized;
    }

    private static boolean isRoleName(String role) {
        try {
            GuildRole.valueOf(role);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
