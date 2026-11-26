package online.yudream.base.plugin.mcguild.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildMember;
import online.yudream.base.plugin.mcguild.domain.service.GuildPermissions;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildRole;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;

/** UUID 权限判定：只认 UUID 不认昵称，角色来自 rank 映射，配置可收紧上传白名单。 */
class GuildPermissionsTest {

    private static final String LEADER_UUID = "11111111-1111-1111-1111-111111111111";
    private static final String OFFICER_UUID = "22222222-2222-2222-2222-222222222222";
    private static final String MEMBER_UUID = "33333333-3333-3333-3333-333333333333";
    private static final String OUTSIDER_UUID = "44444444-4444-4444-4444-444444444444";

    private static Guild sampleGuild() {
        return new Guild("g1", "黎明", "DM", LEADER_UUID, "Alice", 12, 3400, 9000, "一起破晓",
                "", System.currentTimeMillis() - 86_400_000L,
                List.of(new GuildMember(LEADER_UUID, "Alice", "owner", 900, 1L),
                        new GuildMember(OFFICER_UUID, "Bob", "admin", 300, 2L),
                        new GuildMember(MEMBER_UUID, "Carol", "member", 30, 3L)));
    }

    @Test
    void ranksMapToSemanticRoles() {
        GuildSettings settings = GuildSettings.defaults();
        assertEquals(GuildRole.LEADER, settings.roleOf("owner"));
        assertEquals(GuildRole.LEADER, settings.roleOf(" 会长 "));
        assertEquals(GuildRole.OFFICER, settings.roleOf("ADMIN"));
        assertEquals(GuildRole.MEMBER, settings.roleOf("member"));
        // 未配置的 rank 一律按成员处理；空 rank 不是成员
        assertEquals(GuildRole.MEMBER, settings.roleOf("builder"));
        assertEquals(GuildRole.NONE, settings.roleOf(""));
        assertEquals(GuildRole.NONE, settings.roleOf(null));
    }

    @Test
    void sameUuidDifferentFormatIsStillMember() {
        Guild guild = sampleGuild();
        // 32 位紧凑形式与带横线形式必须被视为同一名玩家，否则改名/换格式就能绕过归属判定
        String compact = MEMBER_UUID.replace("-", "");
        var identity = GuildPermissions.identityOf(guild, compact, GuildSettings.defaults());
        assertEquals(GuildRole.MEMBER, identity.role());
        assertEquals(compact.toLowerCase(), identity.userUuid());
    }

    @Test
    void nicknameIsNotAnIdentity() {
        Guild guild = sampleGuild();
        // 用会长昵称当 UUID 必须被拒绝
        assertFalse(GuildPermissions.canEditLogo(guild, "Alice", GuildSettings.defaults()));
        assertFalse(GuildPermissions.canEditLogo(guild, "", GuildSettings.defaults()));
        assertFalse(GuildPermissions.canEditLogo(guild, null, GuildSettings.defaults()));
    }

    @Test
    void outsiderCannotEditLogo() {
        Guild guild = sampleGuild();
        GuildRole role = GuildPermissions.identityOf(guild, OUTSIDER_UUID, GuildSettings.defaults()).role();
        assertEquals(GuildRole.NONE, role);
        assertFalse(GuildPermissions.canEditLogo(guild, OUTSIDER_UUID, GuildSettings.defaults()));
    }

    @Test
    void membersCanEditWhenEnabled() {
        Guild guild = sampleGuild();
        GuildSettings defaults = GuildSettings.defaults();
        assertTrue(GuildPermissions.canEditLogo(guild, LEADER_UUID, defaults));
        assertTrue(GuildPermissions.canEditLogo(guild, OFFICER_UUID, defaults));
        assertTrue(GuildPermissions.canEditLogo(guild, MEMBER_UUID, defaults));
    }

    @Test
    void settingsCanRestrictUploadToLeadersOnly() {
        Guild guild = sampleGuild();
        GuildSettings restricted = new GuildSettings(true, "公会", "level", "会长", "副会长", "成员", "访客",
                List.of("owner"), List.of("admin"), "", 15, true, true,
                1024 * 1024, 256, List.of("image/png"), List.of("LEADER"));
        assertTrue(GuildPermissions.canEditLogo(guild, LEADER_UUID, restricted));
        assertFalse(GuildPermissions.canEditLogo(guild, OFFICER_UUID, restricted));
        assertFalse(GuildPermissions.canEditLogo(guild, MEMBER_UUID, restricted));
        // 术语只影响展示，不影响判定
        assertEquals("会长", restricted.termOf(GuildRole.LEADER));
    }

    @Test
    void disablingUploadBlocksEveryone() {
        Guild guild = sampleGuild();
        GuildSettings disabled = new GuildSettings(true, "公会", "level", "会长", "副会长", "成员", "访客",
                List.of("owner"), List.of("admin"), "", 15, false, true,
                1024 * 1024, 256, List.of("image/png"), List.of("LEADER", "OFFICER", "MEMBER"));
        assertFalse(GuildPermissions.canEditLogo(guild, LEADER_UUID, disabled));
    }

    @Test
    void leaderRankRemovedFromConfigStillCountsAsLeader() {
        Guild guild = sampleGuild();
        // 配置里把 owner 从会长词表删掉时，仍然按 leaderUuid 兜底认会长，避免会长被配置误锁在门外
        GuildSettings misconfigured = new GuildSettings(true, "公会", "level", "会长", "副会长", "成员", "访客",
                List.of("president"), List.of("admin"), "", 15, true, true,
                1024 * 1024, 256, List.of("image/png"), List.of("LEADER"));
        assertEquals(GuildRole.LEADER,
                GuildPermissions.identityOf(guild, LEADER_UUID, misconfigured).role());
        assertTrue(GuildPermissions.canEditLogo(guild, LEADER_UUID, misconfigured));
    }

    @Test
    void missingGuildIsNone() {
        assertEquals(GuildRole.NONE,
                GuildPermissions.identityOf(null, LEADER_UUID, GuildSettings.defaults()).role());
    }
}
