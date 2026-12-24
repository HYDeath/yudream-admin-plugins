package online.yudream.plugin.qqrobot.application.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import org.junit.jupiter.api.Test;

/** 两个机器人配合认人。QQ 20077 登记在官网账号 77 名下。 */
class QqWitnessTest extends GroupLeaveFixture {
    static final long T = 1_800_000_000L;
    final StringBuilder file = new StringBuilder("group 809\nsince " + (T - 600) + "\n");
    final QqWitness witness = new QqWitness(file::toString);

    void seen(long at, String qq, String text) { file.append(at).append(' ').append(qq).append(' ').append(QqWitness.fingerprint(text, false)).append('\n'); }
    Optional<String> find(String member, String text) { return witness.find("809", member, QqWitness.fingerprint(text, false), T * 1000); }
    static PluginMessagingIdentity who(String member) { return new PluginMessagingIdentity("official", "member_openid", member, "app", "group-1", "conn-1"); }
    void legacy(String owner, String qq) { store.save(LegacyMembers.COLLECTION, owner, new HashMap<>(Map.of("owner", owner, "qq", qq, "bound", true, "kick", false))); }

    @Test
    void sameWordsAtTheSameTimeFromOnePersonMatch() {
        seen(T, "20077", " 签到");
        assertEquals(Optional.of("20077"), find("m1", "<@!ABCDEF> /签到！"));
    }

    @Test
    void anotherPersonSayingTheSameNearbyMeansNobodyIsRecognised() {
        seen(T, "20077", "签到");
        seen(T + 6, "20088", "签到");
        assertTrue(find("m1", "签到").isEmpty());
    }

    @Test
    void twoGroupMembersWithTheSameWordsAreNotRecognised() {
        seen(T, "20077", "签到");
        witness.remember("m1", QqWitness.fingerprint("签到", false), T * 1000);
        witness.remember("m2", QqWitness.fingerprint("签到", false), T * 1000 + 4000);
        assertTrue(find("m1", "签到").isEmpty());
        assertTrue(find("m2", "签到").isEmpty());
    }

    @Test
    void differentTextTimeGroupOrFreshConnectionNeverMatches() {
        seen(T - 3, "20077", "签到");
        assertTrue(find("m1", "签到").isEmpty());
        assertTrue(find("m1", "在线").isEmpty());
        seen(T, "20077", "签到");
        assertTrue(witness.find("810", "m1", QqWitness.fingerprint("签到", false), T * 1000).isEmpty());
        assertTrue(witness.find("", "m1", QqWitness.fingerprint("签到", false), T * 1000).isEmpty());
        assertTrue(new QqWitness(() -> file.toString().replace("since " + (T - 600), "since " + (T - 5)))
                .find("809", "m1", QqWitness.fingerprint("签到", false), T * 1000).isEmpty());
        assertTrue(new QqWitness(() -> "").find("809", "m1", QqWitness.fingerprint("签到", false), T * 1000).isEmpty());
        assertTrue(new QqWitness(() -> "bad\n1 2\nx y z\n").find("809", "m1", QqWitness.fingerprint("签到", false), T * 1000).isEmpty());
    }

    /** 服务器时钟比 QQ 慢或快 30 秒时，消息时间就和本机差 30 秒；都要在宿主的 3.5 秒等待时间内认出来。 */
    @Test
    void aWrongServerClockDoesNotDelayRecognition() throws Exception {
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var runs = new ArrayList<java.util.concurrent.Future<?>>();
            for (int skew : new int[]{-30, 0, 30}) runs.add(pool.submit(() -> {
                long sent = System.currentTimeMillis() + skew * 1000L, line = System.nanoTime() + 700_000_000L; // 旧机器人那边晚 0.7 秒才写出来
                var late = new QqWitness(() -> "group 809\nsince " + (sent / 1000 - 600) + "\n"
                        + (System.nanoTime() < line ? "" : sent / 1000 + " 20077 " + QqWitness.fingerprint("在线人数", false) + "\n"));
                assertTimeoutPreemptively(java.time.Duration.ofMillis(3_300), () ->
                        assertEquals(Optional.of("20077"), late.await("809", "m1", " 在线人数", true, sent)), "时钟相差 " + skew + " 秒");
            }));
            for (var run : runs) run.get();
        }
    }

    /** 只 @ 机器人、没写字也能认；没 @ 的空消息不算，同时有两个人这样发就不认。指纹与 onebotd.py 的自检相同。 */
    @Test
    void aBareMentionIsMatchedLikeAnyOtherMessage() {
        String bare = QqWitness.fingerprint(" <@!ABCDEF> 😀", true);
        assertEquals("c3641f8544d7c02f3580b07c0f9887f0", bare);
        assertEquals(QqWitness.fingerprint("签到", false), QqWitness.fingerprint("<@!ABCDEF> 签到", true));
        file.append(T).append(" 20077 ").append(bare).append('\n');
        assertEquals(Optional.of("20077"), witness.find("809", "m1", bare, T * 1000));
        assertTrue(find("m1", " ").isEmpty());
        file.append(T + 5).append(" 20088 ").append(bare).append('\n');
        assertTrue(witness.find("809", "m1", bare, T * 1000).isEmpty());
    }

    @Test
    void messagesWithoutWordsAreIgnored() {
        assertEquals("", QqWitness.fingerprint(" <@!A> 😀 ！", false));
        file.append(T).append(" 20077 \n");
        assertTrue(find("m1", "😀").isEmpty());
    }

    /** 与 onebotd.py 的自检用同一组结果，两边算法必须一致。 */
    @Test
    void fingerprintIsTheSameAsTheServerScript() {
        assertEquals(QqWitness.fingerprint("签到ABC123", false), QqWitness.fingerprint("<@!X> 签 到，ＡＢＣ１２３", false));
        assertEquals("789599c270683e2403c8118909581708", QqWitness.fingerprint("<@!X> 签 到，ＡＢＣ１２３", false));
    }

    @Test
    void recognisedMemberIsUsableAtOnce() {
        legacy("77", "20077");
        assertTrue(links.recognizeQq(who("member-b"), "阿乙", "20077", clock.now));
        assertEquals(Optional.of(77L), links.owner(who("member-b")));
        assertEquals(false, store.findById("qqrobot-member", key("member-b")).orElseThrow().get("hostPending"));
        assertFalse(links.recognizeQq(who("member-b"), "阿乙", "20077", clock.now), "已经生效的不再重复处理");
    }

    @Test
    void codeLinkBecomesUsableOnceTheQqIsProven() {
        legacy("77", "20077");
        links.issue(77L, false);
        links.onGroupMessage(who("member-b"), "阿乙", "604817", clock.now, true);
        assertEquals(true, store.findById("qqrobot-member", key("member-b")).orElseThrow().get("hostPending"));
        assertTrue(links.recognizeQq(who("member-b"), "阿乙", "20077", clock.now));
        assertEquals(false, store.findById("qqrobot-member", key("member-b")).orElseThrow().get("hostPending"));
    }

    @Test
    void unapprovedSharedUnknownOrAlreadyLinkedAccountsAreLeftAlone() {
        legacy("77", "20077");
        standing.put(77L, "NOT_APPROVED");
        assertFalse(links.recognizeQq(who("member-b"), "阿乙", "20077", clock.now));
        standing.put(77L, "APPROVED");
        legacy("78", "20077");
        assertFalse(links.recognizeQq(who("member-b"), "阿乙", "20077", clock.now), "同一个 QQ 登记了两个账号");
        assertFalse(links.recognizeQq(who("member-b"), "阿乙", "29999", clock.now));
        legacy("42", "20042");
        assertFalse(links.recognizeQq(who("member-x"), "别人", "20042", clock.now), "42 在本群已有 member-a");
        assertTrue(links.owner(who("member-b")).isEmpty());
    }

    private String key(String member) {
        return store.findByField("qqrobot-member", "identity", member, 1, 5).getFirst().get("id").toString();
    }
}
