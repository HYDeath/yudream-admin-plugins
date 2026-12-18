package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.domain.GroupSettings;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 验证码关联、退群等待的完整规则。沿用退群测试的合成账号：42 = member-a（已关联），77 = 未关联。 */
class GroupLinkFlowTest extends GroupLeaveFixture {
    static final String CODE = "604827";

    // ---------- 识别 ----------

    @Test
    void onlyStandaloneSixDigitsAreCandidates() {
        for (String text : List.of("604827", "绑定 604827", "绑定604827", "我的验证码是604827，谢谢", "<@!A1B2C3> 604827", "６０４８２７",
                "@机器人 绑定：604827。", "604827\n")) {
            assertEquals(List.of(CODE), QqLinkService.candidates(text), text);
        }
        for (String text : List.of("6048271", "16048270", "13604827000", "QQ 1604827999", "Steve604827", "604827abc", "G604827",
                "604827_", "138-604827", "604827-99", "3.604827", "604827.5", "https://a.b/604827", "<@604827>", "@604827", "60482", "604 827", "")) {
            assertEquals(List.of(), QqLinkService.candidates(text), text);
        }
        assertEquals(List.of(), QqLinkService.candidates(null));
        assertEquals(5, QqLinkService.candidates("111222 222333 333444 444555 555666 666777").size());
    }

    @Test
    void easyToHitNumbersAreNeverIssued() {
        for (String code : List.of("000000", "666888", "123456", "654321", "261218", "202612", "121212")) {
            assertTrue(QqLinkService.guessable(code), code);
        }
        assertFalse(QqLinkService.guessable(CODE));
        digits.addAll(List.of("123456", "888888", "730194"));
        assertEquals("730194", links.issue(77L).get("code"));
    }

    @Test
    void recognisedWithOrWithoutMentionOrPrefixAndOnlyLinkedAfterConfirm() {
        for (String text : List.of(CODE, "绑定 " + CODE, "站点绑定 " + CODE, "<@!BOT> 绑定" + CODE, "我是新人 " + CODE + " 谢谢")) {
            links.issue(77L);
            say("member-b", "阿乙", text);
            var claimed = links.status(77L);
            assertEquals("claimed", claimed.get("state"), text);
            assertEquals("阿乙", claim(claimed).get("nickname"));
            assertFalse(claimed.containsKey("code"), "码只能用一次");
            assertFalse(links.linked(77L), "点「是我」之前不生效");
            assertNull(identities.get(77L));
        }
        links.confirm(77L, claimId(77L));
        assertTrue(links.linked(77L));
        assertEquals("member-b", identities.get(77L).getFirst().identity());
        assertEquals(5, sent.size());
        assertTrue(sent.stream().noneMatch(text -> text.contains(CODE)), "回复里不带验证码");
    }

    @Test
    void numberChatGetsNoReplyEvenWithBindPrefix() {
        links.issue(77L);
        for (String text : List.of("111222", "绑定 111222", "站点绑定 111222", "绑定 验证码 111222", "今天 730194 人", "我QQ1604827999", "13604827000")) {
            say("member-b", "阿乙", text);
        }
        assertEquals(List.of(), sent);
        assertEquals("waiting", links.status(77L).get("state"));
    }

    @Test
    void noActiveCodeMeansCompletelySilent() {
        say("member-b", "阿乙", "绑定 " + CODE);
        say("member-b", "阿乙", CODE);
        assertEquals(List.of(), sent);
    }

    @Test
    void expiredCodeIsIgnored() {
        links.issue(77L);
        clock.advance(QqLinkService.CODE_TTL);
        say("member-b", "阿乙", CODE);
        assertEquals(List.of(), sent);
        assertEquals("idle", links.status(77L).get("state"));
    }

    @Test
    void codeWorksOnceOnly() {
        links.issue(77L);
        say("member-b", "阿乙", CODE);
        say("member-c", "阿丙", CODE);
        assertEquals(1, sent.size());
        assertEquals("阿乙", claim(links.status(77L)).get("nickname"), "后来的人不能顶替");
    }

    @Test
    void newCodeReplacesOldOneAndDropsPendingClaim() {
        digits.addAll(List.of("730194", "815302"));
        links.issue(77L);
        say("member-b", "阿乙", "730194");
        String stale = claimId(77L);
        links.issue(77L);
        assertThrows(QqRobotException.class, () -> links.confirm(77L, stale));
        say("member-b", "阿乙", "730194");
        assertEquals("waiting", links.status(77L).get("state"));
    }

    @Test
    void strangerHittingTheCodeCanBeRejected() {
        links.issue(77L);
        say("stranger", "路人", "猜 " + CODE);
        String stranger = claimId(77L);
        assertEquals("idle", links.reject(77L, stranger).get("state"));
        assertThrows(QqRobotException.class, () -> links.confirm(77L, stranger));
        assertNull(identities.get(77L));
    }

    @Test
    void confirmNeedsTheClaimThatWasShownAndExpires() {
        links.issue(77L);
        say("member-b", "阿乙", CODE);
        assertThrows(QqRobotException.class, () -> links.confirm(77L, "other"));
        assertThrows(QqRobotException.class, () -> links.confirm(42L, claimId(77L)), "别的账号不能替他确认");
        String id = claimId(77L);
        clock.advance(QqLinkService.CODE_TTL);
        assertThrows(QqRobotException.class, () -> links.confirm(77L, id));
        assertNull(identities.get(77L));
    }

    @Test
    void identityOfAnotherAccountIsNeverTakenOver() {
        links.issue(77L);
        say("member-a", "阿甲", CODE);
        assertEquals("conflict", links.status(77L).get("state"));
        assertTrue(sent.getFirst().contains("已关联其他官网账号"));
        assertEquals(List.of(MEMBER), identities.get(42L));
        assertNull(identities.get(77L));
    }

    @Test
    void identityTakenWhileWaitingForConfirmIsNotOverwritten() {
        links.issue(77L);
        say("member-b", "阿乙", CODE);
        identities.put(99L, List.of(identity("member-b", "group-1")));
        assertThrows(QqRobotException.class, () -> links.confirm(77L, claimId(77L)));
        assertNull(identities.get(77L));
    }

    @Test
    void tooManyWrongCodesBlocksThatMemberOnlyAndSilently() {
        links.issue(77L);
        for (int index = 0; index < QqLinkService.MAX_MISSES; index++) say("member-b", "阿乙", "73019" + index);
        say("member-b", "阿乙", CODE);
        assertEquals(List.of(), sent);
        assertEquals("waiting", links.status(77L).get("state"), "超限后正确的码也不认");
        say("member-c", "阿丙", CODE);
        assertEquals("claimed", links.status(77L).get("state"), "不影响其他人");
        clock.advance(QqLinkService.MISS_WINDOW);
        links.issue(77L);
        say("member-b", "阿乙", CODE);
        assertEquals("阿乙", claim(links.status(77L)).get("nickname"), "10 分钟后恢复");
    }

    @Test
    void onlyConfiguredEnabledGroupsCount() {
        links.issue(77L);
        bot.onEvent(message("member-b", "阿乙", CODE, "group-9"));
        assertEquals("waiting", links.status(77L).get("state"), "未配置的群");
        var group = new LinkedHashMap<>(GroupSettings.defaults("group-2").toDocument());
        group.put("enabled", false);
        settings.saveGroup(GroupSettings.fromDocument(group));
        bot.onEvent(message("member-b", "阿乙", CODE, "group-2"));
        assertEquals("waiting", links.status(77L).get("state"), "已停用的群");
        assertEquals(List.of(), sent);
    }

    @Test
    void botItselfIsNotAMember() {
        links.issue(77L);
        say("bot-1", "机器人", CODE);
        assertEquals("waiting", links.status(77L).get("state"));
    }

    @Test
    void codeIsNeverStored() {
        links.issue(77L);
        say("member-b", "阿乙", CODE);
        links.confirm(77L, claimId(77L));
        assertFalse(docs.toString().contains(CODE));
        assertTrue(notices.active().stream().noneMatch(row -> row.toString().contains(CODE)));
    }

    // ---------- 退群等待 ----------

    @Test
    void notifyOnlyIsTheDefaultAndOldSwitchDoesNotEnableLocking() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.remove("groupLeaveMode");
        document.put("autoUnbindOnGroupLeave", true);
        docs.put("qqrobot-settings/bind", document);
        assertEquals("notify", settings.bindSettings().groupLeaveMode());
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of(), titles(), "等待期内不打扰管理员");
        expire();
        assertTrue(locked.isEmpty());
        assertEquals(List.of("QQ 退群（只通知）"), titles());
        assertEquals(List.of("Main", "Alt"), record().get("players"));
        assertEquals("notified", record().get("state"));
        assertFalse(record().toString().contains("member-a"));
    }

    @Test
    void notifyOnlyKeepsBindingsOfUnlinkedPlayers() {
        mode("notify");
        bindings.bindWithResult("stranger", "", "Legacy", "", "group-1", "conn-1", "official", "00000000-0000-4000-8000-0000000000c1");
        leaveAndWait(leave("stranger", "group-1", "conn-1", "official"));
        assertTrue(bindings.findByPlayer("Legacy").isPresent());
        assertEquals(List.of("QQ 退群未对应官网账号"), titles());
    }

    @Test
    void adminWhoKickedSomeoneIsNotTreatedAsTheLeaver() {
        bot.onEvent(new PluginEvent(String.valueOf(clock.now / 1000), "group_member_decrease", "milky", "member-a", "group-1", null, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", "group-1"), "group_member_decrease",
                Map.of("group_id", "group-1", "user_id", "member-a", "native", Map.of("group_openid", "group-1", "op_member_openid", "member-a")),
                "conn-1", "bot-1", "event-1"));
        expire();
        assertTrue(locked.isEmpty());
        assertTrue(links.linked(42L));
    }

    @Test
    void nothingHappensBeforeTenMinutes() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(GroupLeaveService.WAIT - 1);
        leaves.tick();
        assertTrue(locked.isEmpty());
        clock.advance(1);
        leaves.tick();
        assertEquals(2, locked.size());
    }

    @Test
    void rejoinOrSpeakingWithinTenMinutesCancels() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(300_000);
        bot.onEvent(join("member-a", "group-1"));
        expire();
        assertEquals("rejoined", record().get("reason"));
        assertTrue(links.linked(42L));

        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertFalse(links.linked(42L));
        clock.advance(300_000);
        say("member-a", "阿甲", "我又回来了");
        expire();
        assertTrue(locked.isEmpty());
        assertEquals(List.of(), titles());
    }

    @Test
    void someoneElseSpeakingOrAnEarlierMessageDoesNotCancel() {
        var late = message("member-a", "阿甲", "走了", "group-1");
        clock.advance(5_000);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        bot.onEvent(late);
        say("member-b", "阿乙", "他走了");
        expire();
        assertEquals(2, locked.size());
    }

    @Test
    void stillInAnotherEnabledGroupIsNotLocked() {
        settings.saveGroup(GroupSettings.defaults("group-2"));
        identities.put(42L, List.of(MEMBER, identity("member-a2", "group-2")));
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertEquals("other-group", record().get("state"));
        leaveAndWait(leave("member-a2", "group-2", "conn-1", "official"));
        assertEquals(2, locked.size(), "最后一个群也退了才停用");
    }

    /** 宿主每个连接只留一个群身份：先后关联两个群，两个群都要算数。 */
    private void linkSecondGroup() {
        settings.saveGroup(GroupSettings.defaults("group-2"));
        links.issue(42L);
        bot.onEvent(message("member-a2", "阿甲", CODE, "group-2"));
        links.confirm(42L, claimId(42L));
        assertEquals(List.of("member-a2"), identities.get(42L).stream().map(row -> row.identity()).toList());
    }

    @Test
    void linkingASecondGroupKeepsTheFirst() {
        linkSecondGroup();
        assertEquals(2, ((List<?>) links.status(42L).get("links")).size());
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        assertEquals("other-group", record().get("state"));
        leaveAndWait(leave("member-a2", "group-2", "conn-1", "official"));
        assertEquals(2, locked.size(), "最后一个群也退了才停用");
    }

    @Test
    void leavingTheNewerGroupFirstStillCountsTheOlderOne() {
        linkSecondGroup();
        leaveAndWait(leave("member-a2", "group-2", "conn-1", "official"));
        assertTrue(locked.isEmpty());
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
    }

    @Test
    void firstGroupIdentityCannotBeTakenByAnotherAccountAfterLinkingASecond() {
        linkSecondGroup();
        links.issue(77L);
        bot.onEvent(message("member-a", "阿甲", CODE, "group-1"));
        assertEquals("conflict", links.status(77L).get("state"));
        assertFalse(links.linked(77L));
    }

    @Test
    void identityReleasedByAnAdministratorCanBeLinkedAgain() {
        linkSecondGroup();
        identities.remove(42L);
        assertFalse(links.linked(42L));
        links.issue(77L);
        bot.onEvent(message("member-a", "阿甲", CODE, "group-1"));
        links.confirm(77L, claimId(77L));
        assertTrue(links.linked(77L));
        assertFalse(links.linked(42L));
    }

    @Test
    void anotherGroupThatIsDisabledDoesNotCount() {
        identities.put(42L, List.of(MEMBER, identity("member-a2", "group-9")));
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
    }

    @Test
    void waitSurvivesRestart() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(240_000);
        bot = start();
        leaves.tick();
        assertTrue(locked.isEmpty());
        clock.advance(GroupLeaveService.WAIT - 240_000);
        leaves.tick();
        assertEquals(2, locked.size(), "按原来的到期时间继续");
    }

    @Test
    void waitThatExpiredWhileDownGetsAnotherTenMinutes() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(3_600_000);
        bot = start();
        leaves.tick();
        assertTrue(locked.isEmpty(), "停机期间可能已回群但没收到事件");
        say("member-a", "阿甲", "在");
        expire();
        assertTrue(locked.isEmpty());

        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(3_600_000);
        bot = start();
        expire();
        assertEquals(2, locked.size());
    }

    @Test
    void modeIsReadWhenTheWaitEnds() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        mode("notify");
        expire();
        assertTrue(locked.isEmpty());
    }

    @Test
    void temporaryLookupFailureIsRetried() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        rolesDown = true;
        clock.advance(GroupLeaveService.WAIT);
        leaves.tick();
        rolesDown = false;
        clock.advance(61_000);
        leaves.tick();
        assertEquals(2, locked.size());
        assertEquals(List.of("QQ 退群停用"), titles());
    }

    // ---------- 回群重开 ----------

    @Test
    void returningPlayerSendsACodeAgainToReopen() {
        var membership = new GroupMembershipCheck(List::of, List::of, owner -> java.util.Set.of(), null, links);
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
        bot.onEvent(join("member-a", "group-1"));
        assertNotEquals("IN_GROUP", membership.status("42").name(), "只回群不够，还要发码");
        links.issue(42L);
        say("member-a", "阿甲", CODE);
        assertEquals("IN_GROUP", membership.status("42").name(), "身份早已关联，不需要再点确认");
        assertEquals("LINKED", membership.link("42").name());
        clock.advance(QqLinkService.PRESENCE_TTL);
        assertNotEquals("IN_GROUP", membership.status("42").name(), "10 分钟后失效");
        assertEquals("NOT_LINKED", membership.link("77").name());
    }

    @Test
    void leavingAgainInvalidatesTheProofImmediately() {
        links.issue(42L);
        say("member-a", "阿甲", CODE);
        assertTrue(links.recentlyVerified(42L));
        clock.advance(1_000);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertFalse(links.recentlyVerified(42L));
    }

    @Test
    void selfTypedQqNumberIsNotALink() {
        identities.put(77L, List.of(new PluginMessagingIdentity("milky", "qq", "10001000", null, null, null)));
        assertFalse(links.linked(77L));
        links.issue(77L);
        bot.onEvent(new PluginEvent(String.valueOf(clock.now / 1000), "message_receive", "milky", "10001000", "group-1", CODE, null, null,
                Map.of("protocol", "milky", "identityType", "qq"), "message_receive",
                Map.of("message_scene", "group", "sender_nickname", "丁"), "conn-9", "bot-1", "m"));
        assertTrue(links.linked(77L), "在群里发码证明后才算");
    }

    // ---------- 工具 ----------

    private void say(String member, String nickname, String text) {
        bot.onEvent(message(member, nickname, text, "group-1"));
    }

    private PluginEvent message(String member, String nickname, String text, String group) {
        return new PluginEvent(String.valueOf(clock.now / 1000), "message_receive", "milky", member, group, text, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", group), "message_receive",
                Map.of("message_scene", "group", "group_id", group, "sender_nickname", nickname, "mention_self", false), "conn-1", "bot-1", "msg-1");
    }

    private PluginEvent join(String member, String group) {
        return new PluginEvent(String.valueOf(clock.now / 1000), "group_member_increase", "milky", member, group, null, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", group, "message_scene", "group"),
                "group_member_increase", Map.of("group_id", group, "user_id", member), "conn-1", "bot-1", "event-2");
    }

    private static PluginMessagingIdentity identity(String member, String group) {
        return new PluginMessagingIdentity("official", "member_openid", member, "app", group, "conn-1");
    }

    private Map<String, Object> record() {
        return leaves.recent().getFirst();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> claim(Map<String, Object> status) {
        return (Map<String, Object>) status.get("claim");
    }

    private String claimId(Long owner) {
        return String.valueOf(claim(links.status(owner)).get("id"));
    }
}
