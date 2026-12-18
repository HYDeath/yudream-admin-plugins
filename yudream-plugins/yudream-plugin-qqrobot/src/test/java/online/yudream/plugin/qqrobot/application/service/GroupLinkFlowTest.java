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
    static final String CODE = "604817";

    // ---------- 识别 ----------

    @Test
    void onlyStandaloneSixDigitsAreCandidates() {
        for (String text : List.of("604817", "我的验证码是604817，谢谢", "６０４８１７", "604817\n", "<@!A1B2C3> 604817")) {
            assertEquals(List.of(CODE), QqLinkService.candidates(text), text);
        }
        for (String text : List.of("6048170", "1604817", "13604817048", "Steve604817", "604817abc", "G604817", "604817_", "138-604817", "604817-99",
                "3.604817", "604817.5", "12:604817", "https://a.b/604817", "<@604817>", "@604817", "6048", "60481", "604 817", "")) {
            assertEquals(List.of(), QqLinkService.candidates(text), text);
        }
        assertEquals(List.of(), QqLinkService.candidates(null));
    }

    @Test
    void groupMessageMustBeAddressedAndContainNothingElse() {
        for (String text : List.of("604817", "验证码 604817", "@机器人 604817", "我的验证码是604817，谢谢")) {
            assertEquals(java.util.Optional.of(CODE), QqLinkService.submitted(text, true), text);
            assertTrue(QqLinkService.submitted(text, false).isEmpty(), text);
        }
        for (String text : List.of("绑定 604817", "绑定604817", "站点绑定 604817", "绑定：６０４８１７。")) {
            assertEquals(java.util.Optional.of(CODE), QqLinkService.submitted(text, false), text);
        }
        for (String text : List.of("绑定要 604817 块", "这个绑定了 604817 人", "绑定 玩家 604817 号", "绑定 604817 730158", "今天 604817 人在线")) {
            assertTrue(QqLinkService.submitted(text, true).isEmpty(), text);
            assertTrue(QqLinkService.submitted(text, false).isEmpty(), text);
        }
    }

    @Test
    void easyNumbersAreNeverIssuedAndTheRestIsTheGuessingSpace() {
        for (String code : List.of("000000", "888888", "123456", "654321", "012345", "567890", "121212", "112233", "668899", "123123", "199912", "202612")) {
            assertTrue(QqLinkService.guessable(code), code);
        }
        assertFalse(QqLinkService.guessable(CODE));
        long pool = java.util.stream.IntStream.range(0, 1_000_000).filter(value -> !QqLinkService.guessable(String.format("%06d", value))).count();
        assertEquals(995_517, pool, "报告里的猜中概率按这个数计算");
        digits.addAll(List.of("123456", "888888", "730158"));
        assertEquals("730158", links.issue(77L, false).get("code"));
    }

    @Test
    void activeCodesAreUniqueAndAvoidGameCodes() {
        links.attachReserved("815326"::equals);
        digits.addAll(List.of("730158", "730158", "815326", "592641"));
        links.issue(77L, false);
        assertEquals("592641", links.issue(88L, false).get("code"));
        assertTrue(links.activeCode("730158"));
        assertEquals(java.util.Optional.empty(), links.onGroupMessage(identity("member-b", "group-1"), "阿乙", "绑定 815326", clock.now, false), "交给游戏绑定处理");
    }

    @Test
    void sameCodeIsShownUntilUsedOrReplacedAndSurvivesRestart() {
        digits.addAll(List.of("730158", "815326", "592641"));
        assertEquals("730158", links.issue(77L, false).get("code"));
        clock.advance(3 * 24 * 3600_000L);
        assertEquals("730158", links.issue(77L, false).get("code"));
        bot = start();
        assertEquals("730158", links.status(77L).get("code"));
        assertEquals("815326", links.issue(77L, true).get("code"));
        say("member-b", "阿乙", "绑定 730158");
        assertFalse(links.linked(77L), "换掉的旧码作废");
        say("member-b", "阿乙", "绑定 815326");
        assertTrue(links.linked(77L));
        assertEquals("idle", links.status(77L).get("state"));
        assertTrue(docs.keySet().stream().noneMatch(key -> key.startsWith(QqLinkService.CODES)));
    }

    @Test
    void codeLapsesOnlyWhenNobodyLooksAtIt() {
        links.issue(77L, false);
        for (int week = 0; week < 5; week++) {
            clock.advance(7 * 24 * 3600_000L);
            assertEquals(CODE, links.status(77L).get("code"), "一直有人看就一直有效");
        }
        clock.advance(QqLinkService.CODE_IDLE);
        assertEquals("idle", links.status(77L).get("state"));
    }

    @Test
    void onlyApprovedAccountsGetACodeOrTheGroupNumber() {
        settings.saveGroup(withJoin("group-1", "12345678", "https://qm.qq.com/q/abc"));
        standing.put(77L, "NOT_APPROVED");
        assertThrows(QqRobotException.class, () -> links.issue(77L, false));
        assertEquals(List.of(), links.status(77L).get("joinGroups"));
        assertEquals(false, links.status(77L).get("approved"));
        standing.put(77L, "APPROVED");
        assertEquals("{link=https://qm.qq.com/q/abc, name=测试群, number=12345678}",
                new java.util.TreeMap<>((Map<?, ?>) ((List<?>) links.status(77L).get("joinGroups")).getFirst()).toString());
        links.issue(77L, false);
        standing.put(77L, "NOT_APPROVED");
        say("member-b", "阿乙", "绑定 " + CODE);
        assertFalse(links.linked(77L));
        assertTrue(sent.getFirst().contains("没有通过审核"));
    }

    @Test
    void joinNumberAndLinkAreChecked() {
        for (String link : List.of("http://qm.qq.com/q/a", "https://qm.qq.com.evil.test/q/a", "https://a@qm.qq.com/q/a", "https://qm.qq.com:8443/q/a",
                "https://qm.qq.com", "javascript:alert(1)", "https://example.com/?https://qm.qq.com/")) {
            assertThrows(QqRobotException.class, () -> settings.saveGroup(withJoin("group-1", "12345678", link)), link);
        }
        assertThrows(QqRobotException.class, () -> settings.saveGroup(withJoin("group-1", "abc", "")));
        settings.saveGroup(withJoin("group-1", "", ""));
    }

    // ---------- 填对即关联 ----------

    @Test
    void correctCodeLinksAtOnceAndReplyNamesTheQqOnly() {
        links.issue(77L, false);
        say("member-b", "阿乙", "绑定 " + CODE);
        assertTrue(links.linked(77L));
        assertEquals(1, sent.size());
        assertTrue(sent.getFirst().contains("「阿乙」") && !sent.getFirst().contains(CODE) && !sent.getFirst().contains("member-b"), sent.getFirst());
        assertEquals("阿乙", link(77L).get("nickname"));
        say("member-c", "阿丙", "绑定 " + CODE);
        assertEquals(1, ((List<?>) links.status(77L).get("links")).size(), "码只能用一次");
        assertTrue(sent.getLast().contains("验证码不对"));
        assertTrue(siteUsers.findByMessagingIdentity(identity("member-b", "group-1")).isPresent(), "群内指令立即认得");
        assertNull(identities.get(77L), "可解除期间不写宿主");
    }

    @Test
    void mentionedBareDigitsWorkButPlainChatDoesNot() {
        links.issue(77L, false);
        say("member-b", "阿乙", CODE);
        say("member-b", "阿乙", "今天 " + CODE + " 人");
        assertEquals(List.of(), sent);
        assertFalse(links.linked(77L));
        bot.onEvent(mention("member-b", "阿乙", CODE));
        assertTrue(links.linked(77L));
    }

    @Test
    void undoRemovesOnlyThatLinkWithinADay() {
        links.issue(77L, false);
        say("stranger", "路人", "绑定 " + CODE);
        String id = String.valueOf(link(77L).get("id"));
        assertThrows(QqRobotException.class, () -> links.undo(42L, id), "别的账号不能解除");
        assertFalse((Boolean) links.undo(77L, id).get("linked"));
        assertNull(identities.get(77L));
        assertTrue(siteUsers.findByMessagingIdentity(identity("stranger", "group-1")).isEmpty());
        assertThrows(QqRobotException.class, () -> links.undo(77L, id));
        links.issue(77L, false);
        say("member-b", "阿乙", "绑定 " + CODE);
        assertEquals("阿乙", link(77L).get("nickname"), "重新取码即可关联本人");
        links.issue(88L, false);
        say("stranger", "路人", "绑定 " + CODE);
        assertTrue(links.linked(88L), "对方仍可关联自己的账号");
    }

    @Test
    void undoWorksBeforeAnApprovedApplicantHasJoined() {
        links.issue(77L, false);
        links.admit(identity("stranger", "group-1"), "路人", List.of(CODE), clock.now);
        assertEquals("路人", link(77L).get("nickname"));
        links.undo(77L, String.valueOf(link(77L).get("id")));
        assertEquals("never", links.status(77L).get("presence"));
    }

    @Test
    void linkIsWrittenToTheHostAfterADayAndThenCannotBeUndone() {
        links.issue(77L, false);
        say("member-b", "阿乙", "绑定 " + CODE);
        String id = String.valueOf(link(77L).get("id"));
        clock.advance(QqLinkService.UNDO_TTL - 1);
        links.tick();
        assertNull(identities.get(77L));
        bot = start();
        clock.advance(1);
        links.tick();
        assertEquals("member-b", identities.get(77L).getFirst().identity());
        assertTrue(links.linked(77L));
        assertEquals("", link(77L).get("undoUntil"));
        assertThrows(QqRobotException.class, () -> links.undo(77L, id));
    }

    @Test
    void hostDecisionWinsIfTheIdentityWentElsewhereMeanwhile() {
        links.issue(77L, false);
        say("member-b", "阿乙", "绑定 " + CODE);
        identities.put(99L, List.of(identity("member-b", "group-1")));
        clock.advance(QqLinkService.UNDO_TTL);
        links.tick();
        assertNull(identities.get(77L));
        assertFalse(links.linked(77L));
    }

    @Test
    void freshLinkCannotBeUsedToUnbindInTheGroup() {
        var document = new LinkedHashMap<>(settings.bindSettings().toDocument());
        document.put("allowUnbind", true);
        settings.saveBindSettings(online.yudream.plugin.qqrobot.domain.BindSettings.fromDocument(document));
        links.issue(77L, false);
        say("stranger", "路人", "绑定 " + CODE);
        assertEquals(java.util.Optional.of(77L), links.pendingOwner(identity("stranger", "group-1")));
    }

    @Test
    void rowsWrittenByTheLiveVersionStayLinked() {
        // 0.9.34 写入的关联：没有 pendingJoin / hostPending / undoUntil
        var row = new LinkedHashMap<String, Object>(Map.of("owner", "42", "nickname", "阿甲", "left", false, "linkedAt", clock.now - 1000,
                "verifiedAt", clock.now - 1000, "protocol", "official", "identityType", "member_openid", "identity", "member-a", "appId", "app"));
        row.put("groupOpenid", "group-1");
        row.put("connectionId", "conn-1");
        store.save(QqLinkService.MEMBERS, QqLinkService.key(MEMBER), row);
        links.tick();
        assertTrue(links.linked(42L));
        assertEquals("", link(42L).get("undoUntil"));
        assertEquals(java.util.Optional.of(42L), links.owner(MEMBER));
    }

    @Test
    void identityOfAnotherAccountIsNeverTakenOver() {
        links.issue(77L, false);
        say("member-a", "阿甲", "绑定 " + CODE);
        assertEquals("conflict", links.status(77L).get("state"));
        assertTrue(sent.getFirst().contains("已关联其他官网账号"));
        assertEquals(List.of(MEMBER), identities.get(42L));
        assertFalse(links.linked(77L));
    }

    @Test
    void secondQqInTheSameGroupDoesNotReplaceTheFirst() {
        links.issue(42L, false);
        say("member-b", "阿乙", "绑定 " + CODE);
        assertTrue(sent.getFirst().contains("已关联另一个 QQ"));
        assertEquals(List.of(MEMBER), identities.get(42L));
        assertTrue(links.owner(identity("member-b", "group-1")).isEmpty());
    }

    @Test
    void tooManyWrongCodesBlocksThatMemberOnlyAndSilently() {
        links.issue(77L, false);
        for (int index = 0; index < QqLinkService.MAX_MISSES; index++) say("member-b", "阿乙", "绑定 73015" + index);
        assertEquals(QqLinkService.MAX_MISSES, sent.size());
        say("member-b", "阿乙", "绑定 " + CODE);
        assertEquals(QqLinkService.MAX_MISSES, sent.size());
        assertEquals("waiting", links.status(77L).get("state"), "超限后正确的码也不认");
        clock.advance(QqLinkService.MISS_WINDOW);
        say("member-b", "阿乙", "绑定 " + CODE);
        assertTrue(links.linked(77L), "24 小时后恢复");
    }

    @Test
    void onlyConfiguredEnabledGroupsCount() {
        links.issue(77L, false);
        bot.onEvent(message("member-b", "阿乙", "绑定 " + CODE, "group-9"));
        var group = new LinkedHashMap<>(GroupSettings.defaults("group-2").toDocument());
        group.put("enabled", false);
        settings.saveGroup(GroupSettings.fromDocument(group));
        bot.onEvent(message("member-b", "阿乙", "绑定 " + CODE, "group-2"));
        say("bot-1", "机器人", "绑定 " + CODE);
        assertEquals("waiting", links.status(77L).get("state"));
        assertEquals(List.of(), sent);
    }

    // ---------- unionid 比对 ----------

    @Test
    void probeIsOffByDefaultAndKeepsResultsAndFieldNamesOnly() {
        var probe = new UnionProbeService(store, settings, links, (owner, union) -> owner == 42L ? java.util.Optional.of("UNION-A".equals(union)) : java.util.Optional.empty());
        probe.onEvent(raw("member-a", Map.of("union_openid", "UNION-A")));
        assertEquals(List.of(), probe.report().get("records"));
        probe.update(true, false);
        probe.onEvent(raw("member-a", Map.of("union_openid", "UNION-A", "verify_info", Map.of("verify_message", "", "review_qa_list", List.of(Map.of("question", "机密问题", "answer", "604817"))))));
        probe.onEvent(raw("member-a", Map.of("union_openid", "UNION-B")));
        probe.onEvent(raw("member-a", Map.of("author", Map.of("union_openid", "UNION-A"))));
        probe.onEvent(raw("member-b", Map.of("union_openid", "UNION-A")));
        probe.onEvent(raw("member-b", Map.of("member_openid", "member-b")));
        var row = (Map<?, ?>) ((List<?>) probe.report().get("records")).getFirst();
        assertEquals("2/1/1/1", row.get("match") + "/" + row.get("noMatch") + "/" + row.get("notLinked") + "/" + row.get("absent"));
        assertTrue(((List<?>) row.get("fields")).containsAll(List.of("verify_info.verify_message（空）", "verify_info.review_qa_list[].answer", "author.union_openid")));
        for (String secret : List.of("UNION", "member-a", "member-b", "机密", "604817")) assertFalse(row.toString().contains(secret), secret);
    }

    private PluginEvent raw(String member, Map<String, Object> payload) {
        return new PluginEvent(String.valueOf(clock.now / 1000), "group_request", "milky", member, "group-1", null, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", "group-1"),
                "group_request", Map.of("native_type", "GROUP_JOIN_REQUEST", "native", payload), "conn-1", "bot-1", "r");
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
        links.issue(42L, false);
        bot.onEvent(message("member-a2", "阿甲", "绑定 " + CODE, "group-2"));
        clock.advance(QqLinkService.UNDO_TTL);
        links.tick();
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
        links.issue(77L, false);
        bot.onEvent(message("member-a", "阿甲", "绑定 " + CODE, "group-1"));
        assertEquals("conflict", links.status(77L).get("state"));
        assertFalse(links.linked(77L));
    }

    @Test
    void identityReleasedByAnAdministratorCanBeLinkedAgain() {
        linkSecondGroup();
        identities.remove(42L);
        assertFalse(links.linked(42L));
        links.issue(77L, false);
        bot.onEvent(message("member-a", "阿甲", "绑定 " + CODE, "group-1"));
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
    void returningLinkedPlayerNeedsNoCodeToReopen() {
        var membership = new GroupMembershipCheck(List::of, List::of, owner -> java.util.Set.of(), null, links);
        assertNotEquals("IN_GROUP", membership.status("42").name(), "没有退群记录时仍要有在群证明");
        leaveAndWait(leave("member-a", "group-1", "conn-1", "official"));
        assertEquals(2, locked.size());
        assertNotEquals("IN_GROUP", membership.status("42").name());
        bot.onEvent(join("member-a", "group-1"));
        assertEquals("IN_GROUP", membership.status("42").name());
        assertEquals(true, links.status(42L).get("reopenReady"));
        clock.advance(QqLinkService.PRESENCE_TTL);
        assertEquals("IN_GROUP", membership.status("42").name());
        assertEquals("NOT_LINKED", membership.link("77").name());
    }

    @Test
    void leavingAgainInvalidatesTheProofImmediately() {
        links.issue(42L, false);
        say("member-a", "阿甲", "绑定 " + CODE);
        assertTrue(links.provenInGroup(42L));
        clock.advance(1_000);
        bot.onEvent(leave("member-a", "group-1", "conn-1", "official"));
        assertFalse(links.provenInGroup(42L));
    }

    @Test
    void selfTypedQqNumberIsNotALink() {
        identities.put(77L, List.of(new PluginMessagingIdentity("milky", "qq", "10001000", null, null, null)));
        assertFalse(links.linked(77L));
        links.issue(77L, false);
        bot.onEvent(new PluginEvent(String.valueOf(clock.now / 1000), "message_receive", "milky", "10001000", "group-1", "绑定 " + CODE, null, null,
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

    private PluginEvent mention(String member, String nickname, String text) {
        return new PluginEvent(String.valueOf(clock.now / 1000), "message_receive", "milky", member, "group-1", text, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", "group-1", "mentionSelf", true), "message_receive",
                Map.of("message_scene", "group", "group_id", "group-1", "sender_nickname", nickname, "native_type", "GROUP_AT_MESSAGE_CREATE"), "conn-1", "bot-1", "msg-1");
    }

    private static GroupSettings withJoin(String id, String number, String link) {
        var group = new LinkedHashMap<>(GroupSettings.defaults(id).toDocument());
        group.put("displayName", "测试群");
        group.put("joinNumber", number);
        group.put("joinLink", link);
        return GroupSettings.fromDocument(group);
    }

    private Map<?, ?> link(Long owner) {
        return (Map<?, ?>) ((List<?>) links.status(owner).get("links")).getFirst();
    }
}
