package online.yudream.base.plugin.mcguild.domain.service;

import java.util.Objects;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildRole;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;

/**
 * 公会内的权限判定：只认 UUID，不认昵称。
 *
 * <p>「以 UUID 为锚」的理由：玩家可以随时改名，任何按昵称匹配的自助写入口
 * 都会被改名绕过；而 PlayerGuild 的成员表本身就带 UUID，直接比对即可。</p>
 *
 * <p>判定输入全部来自可信快照（同步进来的公会数据）+ 登录态 UUID，
 * 不接受前端传入的「我是会长」之类的自述字段。</p>
 */
public final class GuildPermissions {

    private GuildPermissions() {
    }

    /** 站点用户与其 Minecraft UUID 的绑定。 */
    public record Identity(String userUuid, GuildRole role) {

        public static Identity none() {
            return new Identity("", GuildRole.NONE);
        }

        public boolean bound() {
            return userUuid != null && !userUuid.isBlank();
        }
    }

    /**
     * 解析当站点用户在某公会中的身份。
     *
     * @param guild       公会快照（null 表示公会不存在 → NONE）
     * @param userUuid    登录态绑定的 MC UUID，未绑定传 null/空
     * @param settings    术语与 rank 映射配置
     */
    public static Identity identityOf(Guild guild, String userUuid, GuildSettings settings) {
        if (guild == null || userUuid == null || userUuid.isBlank()) {
            return Identity.none();
        }
        var member = guild.memberOf(userUuid);
        if (member == null) {
            return Identity.none();
        }
        GuildSettings effective = settings == null ? GuildSettings.defaults() : settings;
        GuildRole role = effective.roleOf(member.rank());
        // rank 配置可能把会长 rank 从 LEADER 词表里删掉；此时兜底按 UUID 认会长，
        // 否则「会长被配置错误锁在门外」是权限系统里最难排查的一类故障。
        if (role != GuildRole.LEADER && member.samePlayer(guild.effectiveLeaderUuid())) {
            role = GuildRole.LEADER;
        }
        return new Identity(member.uuid(), role);
    }

    /** 是否允许修改该公会的自助内容（LOGO）。只允许本公会成员，且角色在配置白名单内。 */
    public static boolean canEditLogo(Guild guild, String userUuid, GuildSettings settings) {
        GuildSettings effective = settings == null ? GuildSettings.defaults() : settings;
        if (!effective.logoUploadEnabled()) {
            return false;
        }
        Identity identity = identityOf(guild, userUuid, effective);
        return effective.canUploadLogo(identity.role());
    }

    /** 管理员视角：是否可以管理指定公会（数据源不同，只看管理权限，不看成员关系）。 */
    public static boolean canManage(boolean hasManagePermission) {
        return hasManagePermission;
    }

    public static boolean sameGuild(Guild left, Guild right) {
        return left != null && right != null && Objects.equals(left.guildId(), right.guildId());
    }
}
