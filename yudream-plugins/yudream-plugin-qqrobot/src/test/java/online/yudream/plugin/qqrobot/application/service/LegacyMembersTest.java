package online.yudream.plugin.qqrobot.application.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import org.junit.jupiter.api.Test;

/** 旧机器人绑定的过渡规则。77 = 老玩家（未用验证码关联），42 = 已有官方群身份。 */
class LegacyMembersTest extends GroupLeaveFixture {
    void legacy(long owner, boolean bound, boolean kick) {
        store.save(LegacyMembers.COLLECTION, String.valueOf(owner), Map.of("owner", String.valueOf(owner), "bound", bound, "kick", kick));
    }

    GroupEntryGate gate() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("groupEntryRequired", true);
        document.put("groupEntryUnlinked", "allow");
        settings.saveBindSettings(BindSettings.fromDocument(document));
        return new GroupEntryGate(settings, links, clock);
    }

    @Test
    void boundPlayersPlayWithoutACodeAndGoneOnesMustRejoin() {
        var gate = gate();
        assertTrue(gate.refuse(77L, "APPROVED", 1).isEmpty(), "没有旧记录的账号仍按原设置");
        legacy(77, true, false);
        assertTrue(gate.refuse(77L, "APPROVED", 1).isEmpty());
        assertTrue(links.linked(77L));
        assertEquals("in", links.status(77L).get("legacy"));
        assertTrue(gate.refuse(77L, "NOT_APPROVED", 1).isPresent(), "审核没过的照样不能进");
        legacy(77, false, false);
        assertTrue(gate.refuse(77L, "APPROVED", 1).orElseThrow().contains("存档都还在"));
        assertFalse(links.linked(77L));
        assertEquals("gone", links.status(77L).get("legacy"));
        legacy(77, true, false);
        assertTrue(gate.refuse(77L, "APPROVED", 1).isEmpty(), "重新绑上立即恢复");
    }

    @Test
    void returningPlayerIsRestoredByTheCodeAndOfficialRecordWinsAfterwards() {
        var gate = gate();
        legacy(77, false, false);
        links.issue(77L, false);
        links.onGroupMessage(new online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity("official", "member_openid", "member-b", "app", "group-1", "conn-1"),
                "阿乙", "绑定 604817", clock.now, false);
        assertTrue(gate.refuse(77L, "APPROVED", 1).isEmpty());
        assertEquals("", links.status(77L).get("legacy"));
        legacy(77, true, false);
        bot.onEvent(leave("member-b", "group-1", "conn-1", "official"));
        assertTrue(gate.refuse(77L, "APPROVED", 1).isPresent(), "官方退群事件优先于旧绑定");
        legacy(42, false, true);
        assertTrue(gate.refuse(42L, "APPROVED", 1).isEmpty(), "已有官方关联的不受旧绑定影响");
    }

    @Test
    void unbindingKicksOnceAndOnlyThoseStillGone() {
        gate();
        List<String> kicks = new ArrayList<>();
        bot.attachKicker((name, message) -> { kicks.add(name); return List.of(); });
        legacy(77, false, true);
        legacy(42, false, true);
        bot.kickLegacyGone();
        bot.kickLegacyGone();
        assertEquals(List.of("Other"), kicks);
        legacy(77, true, true);
        bot.kickLegacyGone();
        assertEquals(List.of("Other"), kicks, "踢之前又绑上了就不踢");
    }
}
