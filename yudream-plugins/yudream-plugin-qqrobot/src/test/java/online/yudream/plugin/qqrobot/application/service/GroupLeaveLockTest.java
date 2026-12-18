package online.yudream.plugin.qqrobot.application.service;

import online.yudream.plugin.qqrobot.domain.BindSettings;
import online.yudream.plugin.qqrobot.domain.GroupSettings;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 停用模式下，退群等待到期后的停用以官网账号为准：官网开通的主号没有 qqrobot 绑定记录，也必须被停用。 */
class GroupLeaveLockTest extends GroupLeaveFixture {
    @Test
    void provisionedPrimaryWithoutBindingRecordIsLocked() {
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked);
        assertEquals(List.of("QQ 退群停用"), titles());
        assertTrue(message(0).contains("Main、Alt"), message(0));
        assertFalse(message(0).contains("member-a"), "成员标识须打码");
    }

    @Test
    void repeatedLeaveLocksOnceAndStaysQuiet() {
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
        assertEquals(1, titles().size());
    }

    @Test
    void bindingRecordsOnlySupplementTheSiteAccount() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked, "绑定记录不会造成重复停用");
        assertTrue(bindings.findByPlayer("Main").isEmpty());
    }

    @Test
    void unknownIdentityLocksNobodyAndTellsAdmin() {
        bindings.bindWithResult("stranger", "", "Other", "", "group-1", "conn-1", "official", OTHER);
        bindings.bindWithResult("stranger", "", "Legacy", "", "group-1", "conn-1", "official", "00000000-0000-4000-8000-0000000000c1");
        leaveAndWait(leave("stranger", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(bindings.findByPlayer("Other").isPresent(), "属于官网角色的绑定保留，等管理员核对");
        assertTrue(bindings.findByPlayer("Legacy").isEmpty(), "不属于官网角色的旧绑定照常解除");
        assertEquals(List.of("QQ 退群未对应官网账号"), titles());
        assertTrue(message(0).contains("Other") && message(0).contains("未停用任何游戏登录"), message(0));
    }

    @Test
    void sameOpenidInAnotherGroupOrConnectionIsNotThisPerson() {
        settings.saveGroup(GroupSettings.defaults("group-2"));
        leaveAndWait(leave("member-a", "group-2", "conn-1", "official"));
        leaveAndWait(leave("member-a", "group-1", "conn-2", "official"));
        assertTrue(locked.isEmpty());
        assertEquals(Set.of("QQ 退群未对应官网账号"), Set.copyOf(titles()));
    }

    @Test
    void oneFailedRoleIsKeptAndReportedOthersStillLocked() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        broken.add(MAIN);
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + ALT), locked);
        assertTrue(bindings.findByPlayer("Main").isPresent(), "停用失败保留绑定");
        assertEquals(Set.of("QQ 退群停用", "QQ 退群停用未完成"), Set.copyOf(titles()));
        assertEquals(2, titles().size());
    }

    @Test
    void roleLookupFailureChangesNothingAndTellsAdmin() {
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        rolesDown = true;
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(bindings.findByPlayer("Main").isPresent());
        assertEquals(List.of("QQ 退群解绑未完成"), titles());
    }

    @Test
    void bindingPointingAtAnotherAccountsRoleIsNotLocked() {
        bindings.bindWithResult("member-a", "", "Other", "", "group-1", "conn-1", "official", OTHER);
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("42:" + MAIN, "42:" + ALT), locked);
        assertTrue(bindings.findByPlayer("Other").isPresent());
        assertTrue(titles().contains("QQ 退群解绑未完成"));
    }

    @Test
    void switchOffKeepsEverything() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("groupLeaveMode", "off");
        settings.saveBindSettings(BindSettings.fromDocument(document));
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertTrue(titles().isEmpty());
    }
}
