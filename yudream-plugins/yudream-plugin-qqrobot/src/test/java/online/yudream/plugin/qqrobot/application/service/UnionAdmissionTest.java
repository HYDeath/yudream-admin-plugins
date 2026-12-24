package online.yudream.plugin.qqrobot.application.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import org.junit.jupiter.api.Test;

/** 凭 unionid 免验证码。77 用 U77 登录过；42 = member-a 已关联。 */
class UnionAdmissionTest extends GroupLeaveFixture {
    final Map<String, Long> logins = new HashMap<>(Map.of("U77", 77L, "U42", 42L));
    { links.attachUnionOwner(union -> Optional.ofNullable(logins.get(union))); }

    static PluginMessagingIdentity who(String member) {
        return new PluginMessagingIdentity("official", "member_openid", member, "app", "group-1", "conn-1");
    }

    QqLinkService.JoinDecision apply(String member, String union, String... answers) {
        return links.admit(who(member), "昵称", List.of(answers), clock.now, union);
    }

    @Test
    void sameQqAsTheWebsiteLoginNeedsNoCode() {
        assertEquals(QqLinkService.JoinOutcome.APPROVE, apply("member-b", "U77").outcome());
        assertEquals(QqLinkService.Presence.PENDING, links.presence(77L));
        assertTrue(links.back(who("member-b"), clock.now + 1000));
        assertEquals(QqLinkService.Presence.IN, links.presence(77L));
    }

    @Test
    void unapprovedOrSecondQqIsStillRefused() {
        standing.put(77L, "NOT_APPROVED");
        assertEquals(QqLinkService.JoinOutcome.REJECT, apply("member-b", "U77").outcome());
        assertEquals(QqLinkService.JOIN_OTHER_QQ, apply("member-x", "U42").reason());
        assertTrue(links.owner(who("member-b")).isEmpty());
    }

    @Test
    void unknownUnionFallsBackToTheCode() {
        assertEquals(QqLinkService.JOIN_NO_CODE, apply("member-b", "U-unknown").reason());
        assertEquals(QqLinkService.JOIN_NO_CODE, apply("member-b", "").reason());
        links.issue(77L, false);
        assertEquals(QqLinkService.JoinOutcome.APPROVE, apply("member-b", "U-unknown", "604817").outcome());
    }

    @Test
    void someoneElsesCodeCannotOverrideTheRecognisedQq() {
        links.issue(77L, false);
        logins.put("U88", 88L);
        assertEquals(QqLinkService.JoinOutcome.APPROVE, apply("member-c", "U88", "604817").outcome());
        assertEquals(Optional.of(88L), links.owner(who("member-c")));
        assertFalse(links.linked(77L));
    }

    @Test
    void failedLookupIsRetriedNotRejected() {
        links.attachUnionOwner(union -> { throw new IllegalStateException("down"); });
        assertThrows(IllegalStateException.class, () -> apply("member-b", "U77"));
    }

    @Test
    void memberAlreadyInTheGroupIsLinkedWhenSpeakingButNotAfterDenying() {
        links.issue(77L, false);
        links.onGroupMessage(who("member-b"), "阿乙", "604817", clock.now, true);
        assertTrue(links.linked(77L));
        String id = String.valueOf(((Map<?, ?>) ((List<?>) links.status(77L).get("links")).getFirst()).get("id"));
        links.undo(77L, id);
        links.recognize(who("member-b"), "阿乙", "U77", clock.now);
        assertFalse(links.linked(77L));
    }

    GroupRosterImport roster(online.yudream.base.plugin.spi.system.messaging.PluginMessagingRawService raw) {
        store.save(GroupRosterImport.COLLECTION, "request", Map.of("pending", true, "appId", "app"));
        return new GroupRosterImport(store, () -> List.of("group-1"), () -> List.of(
                new online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection("conn-1", "bot", "qq", "bot-1", "official")), raw, links, 0);
    }

    Map<?, ?> result() {
        return (Map<?, ?>) ((List<?>) docs.get(GroupRosterImport.COLLECTION + "/request").get("results")).getFirst();
    }

    @Test
    void rosterIsCheckedOnceAcrossPagesAndLinksSilently() {
        List<String> calls = new ArrayList<>();
        var roster = roster((connection, method, payload) -> {
            calls.add(method);
            return java.util.concurrent.CompletableFuture.completedFuture(method.contains("cursor=")
                    ? Map.of("members", List.of(Map.of("member_openid", "member-b", "union_openid", "U77")), "next_cursor", "")
                    : Map.of("members", List.of(Map.of("member_openid", "stranger"), Map.of("member_openid", "bot-2", "bot", true)), "next_cursor", "p2"));
        });
        roster.runIfRequested();
        roster.runIfRequested();
        assertEquals(2, calls.size(), "只跑一次，共两页");
        assertEquals(2, result().get("members"));
        assertEquals(1, result().get("linked"));
        assertEquals(true, result().get("complete"));
        assertTrue(links.linked(77L));
        assertTrue(sent.isEmpty());
    }

    @Test
    void refusedRosterIsReportedAndNotRetried() {
        var roster = roster((connection, method, payload) -> java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("11253 no permission")));
        roster.runIfRequested();
        assertTrue(String.valueOf(result().get("error")).contains("11253"));
        assertEquals(false, docs.get(GroupRosterImport.COLLECTION + "/request").get("pending"));
    }
}
