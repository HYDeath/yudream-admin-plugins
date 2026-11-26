package online.yudream.base.plugin.mcguild.application.dto;

import java.util.List;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildRole;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;

/**
 * 公会对外视图。
 *
 * <p>长 ID 一律按字符串下发（宿主全局把 Long 序列化为字符串，这里直接给字符串，
 * 前端就不需要区分类型）；只有等级、人数、贡献这类确定在 int 范围内的数字才按数字下发。</p>
 */
public final class GuildViews {

    private GuildViews() {
    }

    /** 列表/排行榜行。 */
    public record Summary(
            String id,
            String name,
            String tag,
            String leaderName,
            int level,
            long experience,
            long contribution,
            int memberCount,
            String slogan,
            boolean hasLogo,
            String logoUrl,
            long createdAt
    ) {
        public static Summary of(Guild guild) {
            return new Summary(guild.guildId(), guild.name(), guild.tag(), guild.effectiveLeaderName(),
                    guild.level(), guild.experience(), guild.contribution(), guild.memberCount(),
                    guild.slogan(), guild.hasLogo(), GuildViews.logoUrl(guild.guildId(), guild.hasLogo()),
                    guild.createdAt());
        }
    }

    /** 详情页：含成员与当前访问者的身份。 */
    public record Detail(
            Summary guild,
            List<MemberView> members,
            String viewerRole,
            String viewerRoleTerm,
            boolean canEditLogo
    ) {
    }

    /** 成员行；role 是语义角色码，roleLabel 是按配置术语渲染的展示名。 */
    public record MemberView(
            String uuid,
            String name,
            String rank,
            String role,
            String roleLabel,
            long contribution,
            long joinedAt
    ) {
        public static MemberView of(GuildMember member, GuildSettings settings) {
            GuildRole role = settings.roleOf(member.rank());
            return new MemberView(member.uuid(), member.displayName(), member.rank(), role.name(),
                    settings.termOf(role), member.contribution(), member.joinedAt());
        }
    }

    /** 排行榜行：额外带名次。 */
    public record RankingEntry(int rank, Summary guild) {
    }

    /** 分页包装。 */
    public record Page<T>(List<T> records, long total, int page, int size) {
    }

    /** 站点公开元信息：标题与术语，供官网页面渲染列头与筛选。 */
    public record SiteMeta(
            String title,
            boolean publicEnabled,
            String defaultSort,
            java.util.Map<String, String> terms,
            boolean logoUploadEnabled
    ) {
    }

    static String logoUrl(String guildId, boolean hasLogo) {
        if (!hasLogo || guildId == null || guildId.isBlank()) {
            return "";
        }
        return "guilds/" + guildId + "/logo";
    }
}
