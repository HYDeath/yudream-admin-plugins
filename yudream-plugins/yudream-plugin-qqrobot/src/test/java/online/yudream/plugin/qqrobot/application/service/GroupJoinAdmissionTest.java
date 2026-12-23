package online.yudream.plugin.qqrobot.application.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.application.service.QqLinkService.JoinOutcome;
import online.yudream.plugin.qqrobot.application.service.QqLinkService.Presence;
import online.yudream.plugin.qqrobot.domain.BindSettings;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 入群申请核对与「在群内才能进服」。合成账号：42 = member-a（已关联），77 / 88 = 未关联。 */
class GroupJoinAdmissionTest extends GroupLeaveFixture {
    static final String CODE = "604817";

    static PluginMessagingIdentity who(String member, String group) {
        return new PluginMessagingIdentity("official", "member_openid", member, "app", group, "conn-1");
    }

    QqLinkService.JoinDecision apply(String member, String... answers) {
        return links.admit(who(member, "group-1"), "昵称-" + member, List.of(answers), clock.now);
    }

    void event(String type, String member, String content) {
        bot.onEvent(new PluginEvent(String.valueOf(clock.now / 1000), type, "milky", member, "group-1", content, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", "group-1"),
                type, Map.of(), "conn-1", "bot-1", "event-" + clock.now));
    }

    // ---------- 入群申请 ----------

    @Test
    void approvedPlayerWithCodeIsAdmittedAndLinkedButNotYetInGroup() {
        links.issue(77L, false);
        assertEquals(JoinOutcome.APPROVE, apply("member-b", "我的验证码 " + CODE).outcome());
        assertEquals("member-b", siteUsers.listMessagingIdentities(77L).getFirst().identity(), "放行的同时写入关联");
        assertFalse(links.linked(77L), "发出放行不等于已经入群");
        assertEquals(Presence.PENDING, links.presence(77L));
        assertEquals("pending", links.status(77L).get("presence"));
        clock.advance(5_000);
        event("group_member_increase", "member-b", "");
        assertEquals(Presence.IN, links.presence(77L));
        assertTrue(links.linked(77L));
        assertTrue(links.provenInGroup(77L), "刚入群即可在官网重新开通");
        assertEquals("昵称-member-b", ((Map<?, ?>) ((List<?>) links.status(77L).get("links")).getFirst()).get("nickname"));
    }

    @Test
    void approveOnlyGroupLeavesUnknownApplicantsToTheAdmins() {
        links.issue(77L, false);
        assertEquals(JoinOutcome.REJECT, apply("member-b", "没有验证码").forGroup(false).outcome());
        var left = apply("member-b", "没有验证码").forGroup(true);
        assertEquals(JoinOutcome.IGNORED, left.outcome(), "过渡期不拒绝");
        assertEquals(QqLinkService.JOIN_NO_CODE, left.reason(), "原因留给日志，和没有启用的群区分开");
        assertEquals(JoinOutcome.APPROVE, apply("member-b", CODE).forGroup(true).outcome(), "认得的人照常通过");
    }

    @Test
    void firstMessageAlsoConfirmsTheJoin() {
        links.issue(77L, false);
        apply("member-b", CODE);
        clock.advance(5_000);
        event("message_receive", "member-b", "大家好");
        assertEquals(Presence.IN, links.presence(77L));
    }

    @Test
    void messageFromBeforeTheRequestDoesNotConfirm() {
        links.issue(77L, false);
        apply("member-b", CODE);
        clock.advance(-60_000);
        event("message_receive", "member-b", "旧消息");
        clock.advance(60_000);
        assertEquals(Presence.PENDING, links.presence(77L));
    }

    @Test
    void codeWorksOnlyOnceAndLapsesWhenUnused() {
        links.issue(77L, false);
        assertEquals(JoinOutcome.APPROVE, apply("member-b", CODE).outcome());
        assertEquals(QqLinkService.JOIN_WRONG_CODE, apply("member-c", CODE).reason());
        links.issue(88L, false);
        clock.advance(QqLinkService.CODE_IDLE);
        assertEquals(QqLinkService.JOIN_WRONG_CODE, apply("member-c", CODE).reason());
        assertFalse(links.linked(88L));
    }

    @Test
    void everyoneElseIsRejectedWithAReason() {
        assertEquals(QqLinkService.JOIN_NO_CODE, apply("member-c").reason());
        assertEquals(QqLinkService.JOIN_NO_CODE, apply("member-c", "朋友推荐来的").reason());
        assertEquals(QqLinkService.JOIN_WRONG_CODE, apply("member-c", "730158").reason());
        assertEquals(QqLinkService.JOIN_NO_CODE, apply("member-c", "QQ 1604899").reason(), "不从长号码里截取");
        assertEquals(QqLinkService.JOIN_ONE_CODE, apply("member-c", CODE + " 730158 815326").reason(), "一次申请只核对一个码");
        for (String state : List.of("NOT_APPROVED", "RESTRICTED", "DISABLED")) {
            standing.put(77L, "APPROVED");
            links.issue(77L, false);
            standing.put(77L, state);
            var decision = apply("member-b", CODE);
            assertEquals(JoinOutcome.REJECT, decision.outcome(), state);
            assertTrue(decision.reason().startsWith("官网账号"), decision.reason());
            assertNull(identities.get(77L));
            assertEquals("waiting", links.status(77L).get("state"), "没过审不消耗验证码");
        }
        for (String reason : List.of(QqLinkService.JOIN_NO_CODE, QqLinkService.JOIN_WRONG_CODE, QqLinkService.JOIN_BLOCKED,
                QqLinkService.JOIN_TAKEN, QqLinkService.JOIN_OTHER_QQ)) assertTrue(reason.length() <= 30, reason);
    }

    @Test
    void linkedApprovedMemberRejoinsWithoutCodeButNotAfterApprovalIsRevoked() {
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(GroupLeaveService.WAIT + 1);
        assertEquals(Presence.OUT, links.presence(42L));
        assertEquals(JoinOutcome.APPROVE, apply("member-a").outcome());
        assertEquals(Presence.PENDING, links.presence(42L));
        clock.advance(2_000);
        event("group_member_increase", "member-a", "");
        assertEquals(Presence.IN, links.presence(42L));
        standing.put(42L, "NOT_APPROVED");
        assertEquals(JoinOutcome.REJECT, apply("member-a").outcome());
    }

    @Test
    void missedLeaveEventIsCorrectedByTheNewRequestButAReplayedOneIsNot() {
        links.issue(77L, false);
        apply("member-b", CODE);
        long applied = clock.now;
        clock.advance(5_000);
        event("group_member_increase", "member-b", "");
        links.admit(who("member-b", "group-1"), "x", List.of(), applied);
        assertEquals(Presence.IN, links.presence(77L), "同一申请重复投递不改状态");
        clock.advance(3_600_000);
        apply("member-b");
        assertEquals(Presence.PENDING, links.presence(77L), "又来申请说明已经不在群里");
    }

    @Test
    void lookupFailureNeitherApprovesNorConsumesTheCode() {
        links.issue(77L, false);
        standing.put(77L, "DOWN");
        assertThrows(IllegalStateException.class, () -> apply("member-b", CODE));
        standing.put(77L, "APPROVED");
        assertEquals(Presence.NEVER, links.presence(77L));
        assertEquals(JoinOutcome.APPROVE, apply("member-b", CODE).outcome(), "恢复后同一个码仍可用");
    }

    @Test
    void guessingIsLimitedPerApplicantEvenWithTheRightCode() {
        links.issue(77L, false);
        for (int index = 0; index < QqLinkService.MAX_MISSES; index++) apply("member-x", "73015" + index);
        assertEquals(QqLinkService.JOIN_BLOCKED, apply("member-x", CODE).reason());
        assertEquals(JoinOutcome.APPROVE, apply("member-b", CODE).outcome(), "不影响其他人");
        // 群消息与入群申请共用一个计数
        links.issue(88L, false);
        clock.advance(1_000);
        assertEquals(QqLinkService.JOIN_BLOCKED, apply("member-x", CODE).reason());
        clock.advance(QqLinkService.MISS_WINDOW);
        assertEquals(JoinOutcome.APPROVE, apply("member-x", CODE).outcome());
    }

    @Test
    void oneWebsiteAccountAdmitsOnlyOneQqPerGroup() {
        links.issue(77L, false);
        apply("member-b", CODE);
        links.issue(77L, false);
        assertEquals(QqLinkService.JOIN_OTHER_QQ, apply("member-friend", CODE).reason());
        assertEquals(List.of("member-b"), siteUsers.listMessagingIdentities(77L).stream().map(PluginMessagingIdentity::identity).toList());
    }

    @Test
    void identityOfAnotherAccountIsNeverMoved() {
        links.issue(77L, false);
        assertEquals(JoinOutcome.APPROVE, apply("member-a", CODE).outcome(), "按本人已有关联放行，不看填了谁的码");
        assertEquals(List.of(MEMBER), identities.get(42L));
        assertNull(identities.get(77L));
        assertEquals("waiting", links.status(77L).get("state"));
    }

    @Test
    void groupWidePauseStopsRotatingAccountsButNotReturningPlayers() {
        links.issue(77L, false);
        for (int index = 0; index < QqLinkService.GROUP_MAX_MISSES; index++) apply("sock-" + index, "730158");
        assertEquals(QqLinkService.JOIN_PAUSED, apply("member-b", CODE).reason());
        assertEquals(JoinOutcome.APPROVE, apply("member-a").outcome(), "已关联的玩家不受影响");
        assertEquals(Boolean.TRUE, ((Map<?, ?>) ((List<?>) links.guard().get("groups")).getFirst()).get("paused"));
        links.resetGuard();
        assertEquals(JoinOutcome.APPROVE, apply("member-b", CODE).outcome());
    }

    @Test
    void birthYearInAnotherAnswerDoesNotGetInTheWay() {
        links.issue(77L, false);
        assertEquals(JoinOutcome.APPROVE, apply("member-b", "200508", "验证码" + CODE).outcome());
    }

    @Test
    void groupsNotConfiguredHereAreLeftAlone() {
        var decision = links.admit(who("member-b", "group-9"), "", List.of(CODE), clock.now);
        assertEquals(JoinOutcome.IGNORED, decision.outcome());
        assertEquals("", decision.forGroup(true).reason(), "没有启用的群不带原因");
    }

    @Test
    void simultaneousRequestsWithOneCodeAdmitExactlyOne() throws Exception {
        links.issue(77L, false);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var results = new ArrayList<java.util.concurrent.Future<QqLinkService.JoinDecision>>();
        for (int index = 0; index < 8; index++) {
            String member = "racer-" + index;
            results.add(pool.submit(() -> apply(member, CODE)));
        }
        int approved = 0;
        for (var result : results) if (result.get().outcome() == JoinOutcome.APPROVE) approved++;
        pool.shutdown();
        assertEquals(1, approved);
        assertEquals(1, siteUsers.listMessagingIdentities(77L).size());
    }

    @Test
    void usedCodeIsRemovedEverywhere() {
        links.issue(77L, false);
        apply("member-c", "730158");
        apply("member-b", CODE);
        assertFalse(docs.toString().contains("code=" + CODE));
    }

    // ---------- 在群内才能进服 ----------

    GroupEntryGate gate(String unlinked, String until) {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("groupEntryRequired", true);
        document.put("groupEntryUnlinked", unlinked);
        document.put("groupEntryUnlinkedUntil", until);
        settings.saveBindSettings(BindSettings.fromDocument(document));
        return new GroupEntryGate(settings, links, clock);
    }

    static boolean refused(Optional<String> refusal, String text) {
        return refusal.filter(value -> value.contains(text)).isPresent();
    }

    @Test
    void offByDefaultAndChecksNothing() {
        assertFalse(settings.bindSettings().groupEntryRequired());
        var gate = new GroupEntryGate(settings, null, clock);
        assertTrue(gate.refuse(77L, "NOT_APPROVED", 0).isEmpty());
        assertTrue(gate.refuseUnknownPlayer().isEmpty());
    }

    @Test
    void leavingTheGroupStopsPlayAtOnce() {
        var gate = gate("allow", "");
        assertTrue(gate.refuse(42L, "APPROVED", 1).isEmpty());
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertTrue(refused(gate.refuse(42L, "APPROVED", 1), "不在服务器 QQ 群"), "关联过又退群的不算从未关联");
        apply("member-a");
        assertTrue(refused(gate.refuse(42L, "APPROVED", 1), "正式进入 QQ 群后"));
        clock.advance(2_000);
        event("group_member_increase", "member-a", "");
        assertTrue(gate.refuse(42L, "APPROVED", 1).isEmpty());
    }

    @Test
    void leavingKicksOnlineRolesAtOnceAndAgainWhileWaiting() {
        gate("allow", "");
        List<String> kicks = new java.util.ArrayList<>();
        bot.attachKicker((name, message) -> {
            assertTrue(message.contains("已退出服务器 QQ 群"));
            kicks.add(name);
            return List.of(new online.yudream.plugin.qqrobot.bridge.BridgeHub.KickDispatch(name + "@s", ""));
        });
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of("Main", "Alt"), kicks, "主号和小号当场踢出");
        leaves.tick();
        assertEquals(4, kicks.size(), "等待期间补踢刚进服的");
        clock.advance(2_000);
        event("group_member_increase", "member-a", "");
        leaves.tick();
        assertEquals(4, kicks.size(), "回群后不再踢");
        rolesDown = true;
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(4, kicks.size(), "角色查不到时不抛出，等下一轮");
    }

    @Test
    void leavingDoesNotKickWhenGateOffOrStillInAnotherGroup() {
        List<String> kicks = new java.util.ArrayList<>();
        bot.attachKicker((name, message) -> { kicks.add(name); return List.of(); });
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of(), kicks, "没开入群才能进服");
        clock.advance(2_000);
        event("group_member_increase", "member-a", "");
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-2"));
        gate("block", "");
        links.issue(42L, false);
        links.onGroupMessage(who("member-a2", "group-2"), "A", CODE, clock.now, true);
        clock.advance(2_000);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(List.of(), kicks, "还在另一个群");
    }

    @Test
    void anotherEnabledGroupIsEnoughAndDisabledGroupIsNot() {
        settings.saveGroup(online.yudream.plugin.qqrobot.domain.GroupSettings.defaults("group-2"));
        var gate = gate("block", "");
        links.issue(42L, false);
        links.onGroupMessage(who("member-a2", "group-2"), "A", CODE, clock.now, true);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        clock.advance(GroupLeaveService.WAIT + 1);
        assertTrue(gate.refuse(42L, "APPROVED", 1).isEmpty(), "还在另一个群");
        settings.deleteGroup("group-2");
        assertTrue(refused(gate.refuse(42L, "APPROVED", 1), "不在服务器 QQ 群"));
    }

    @Test
    void accountMustStayApproved() {
        var gate = gate("allow", "");
        assertTrue(refused(gate.refuse(42L, "NOT_APPROVED", 1), "没有通过审核"));
        assertTrue(refused(gate.refuse(42L, "RESTRICTED", 1), "受限"));
        assertTrue(refused(gate.refuse(42L, "DISABLED", 1), "受限"));
        assertThrows(IllegalStateException.class, () -> gate.refuse(42L, "SOMETHING", 1));
    }

    @Test
    void neverLinkedPlayersFollowTheirOwnSetting() {
        gate("allow", "");
        long since = settings.bindSettings().groupEntrySince();
        assertTrue(since > 0);
        assertTrue(gate("allow", "").refuse(77L, "APPROVED", since - 1).isEmpty());
        assertTrue(refused(gate("allow", "").refuse(77L, "APPROVED", since), "需要先加入 QQ 群"), "开启之后的新玩家必须进群");
        assertTrue(refused(gate("allow", "").refuse(77L, "APPROVED", 0), "需要先加入 QQ 群"), "时间不明按新玩家");
        assertTrue(refused(gate("block", "").refuse(77L, "APPROVED", since - 1), "需要先加入 QQ 群"));
        // 时钟固定在 2027-01-15（北京时间）
        assertTrue(gate("until", "2027-01-15").refuse(77L, "APPROVED", since - 1).isEmpty(), "当天仍可进");
        assertTrue(refused(gate("until", "2027-01-14").refuse(77L, "APPROVED", since - 1), "需要先加入 QQ 群"));
        assertTrue(gate("until", "2027-01-15").refuseUnknownPlayer().isEmpty());
        assertTrue(refused(gate("block", "").refuseUnknownPlayer(), "官网注册并通过审核"));
        assertEquals(since, settings.bindSettings().groupEntrySince(), "改处理方式不重置开启时间");
    }

    @Test
    void turningItOnNeedsAChoiceAndAConfiguredGroup() {
        assertThrows(QqRobotException.class, () -> gate("", ""));
        assertThrows(QqRobotException.class, () -> gate("until", "明年"));
        settings.deleteGroup("group-1");
        assertTrue(assertThrows(QqRobotException.class, () -> gate("block", "")).getMessage().contains("QQ 群"));
        assertFalse(settings.bindSettings().groupEntryRequired());
    }

    // ---------- 两个游戏 ID ----------

    @Test
    void bindingCountsWebsiteRolesAndRecordsTogether() {
        Map<String, String> website = new LinkedHashMap<>(Map.of(MAIN.replace("-", ""), "Main"));
        bindings.websiteRoles(owner -> website);
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN);
        bindings.bindWithResult("member-a", "", "Alt", "", "group-1", "conn-1", "official", ALT);
        var third = assertThrows(QqRobotException.class, () ->
                bindings.bindWithResult("member-a", "", "Third", "", "group-1", "conn-1", "official", OTHER));
        assertTrue(third.getMessage().contains("最多 2 个游戏 ID"), third.getMessage());
        assertEquals(2, bindings.boundRoles(42L).size());
    }

    @Test
    void mainWithoutBindingRecordStillTakesASlot() {
        bindings.websiteRoles(owner -> Map.of(MAIN.replace("-", ""), "Main"));
        bindings.bindWithResult("member-a", "", "Alt", "", "group-1", "conn-1", "official", ALT);
        assertThrows(QqRobotException.class, () ->
                bindings.bindWithResult("member-a", "", "Third", "", "group-1", "conn-1", "official", OTHER));
        bindings.bindWithResult("member-a", "", "Main", "", "group-1", "conn-1", "official", MAIN); // 已占用名额的可以补绑定
    }

    @Test
    void limitCannotBeRaisedInSettings() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("accountsPerSocial", 20);
        assertEquals(2, settings.saveBindSettings(BindSettings.fromDocument(document)).accountsPerSocial());
    }

    @Test
    void roleLookupFailureRefusesTheBinding() {
        bindings.websiteRoles(owner -> { throw QqRobotException.unavailable("暂时无法核对"); });
        assertEquals(503, assertThrows(QqRobotException.class, () ->
                bindings.bindWithResult("member-a", "", "Alt", "", "group-1", "conn-1", "official", ALT)).status());
    }
}
