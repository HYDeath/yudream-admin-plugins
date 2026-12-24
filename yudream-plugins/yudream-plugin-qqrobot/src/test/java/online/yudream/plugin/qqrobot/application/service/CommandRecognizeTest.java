package online.yudream.plugin.qqrobot.application.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import online.yudream.base.plugin.spi.system.messaging.PluginEvent;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.domain.GroupSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 群里直接发指令（不 @ 机器人）时先认人。QQ 20077 登记在官网账号 77 名下，member-b 是他的群身份。 */
class CommandRecognizeTest extends GroupLeaveFixture {
    @TempDir Path dir;
    final PluginMessagingIdentity who = new PluginMessagingIdentity("official", "member_openid", "member-b", "app", "group-1", "conn-1");

    @BeforeEach
    void witness() {
        var group = new LinkedHashMap<>(GroupSettings.defaults("group-1").toDocument());
        group.put("joinNumber", "809808");
        settings.saveGroup(GroupSettings.fromDocument(group));
        legacy("77", "20077");
        bot.attachWitness(new QqWitness(dir.resolve("qq-witness.txt")));
    }

    void legacy(String owner, String qq) { store.save(LegacyMembers.COLLECTION, owner, new HashMap<>(Map.of("owner", owner, "qq", qq, "bound", true, "kick", false))); }

    void say(String text, boolean mentioned, String... people) throws Exception {
        long at = clock.now / 1000;
        var file = new StringBuilder("group 809808\nsince " + (at - 600) + "\n");
        for (String qq : people) file.append(at).append(' ').append(qq).append(' ').append(QqWitness.fingerprint(text, mentioned)).append('\n');
        Files.writeString(dir.resolve("qq-witness.txt"), file);
        var event = new PluginEvent(String.valueOf(at), "message_receive", "milky", "member-b", "group-1", text, null, null,
                Map.of("protocol", "official", "appId", "app", "identityType", "member_openid", "groupOpenid", "group-1", "mentionSelf", mentioned),
                "message_receive", Map.of("group_id", "group-1", "user_id", "member-b", "native_type", mentioned ? "GROUP_AT_MESSAGE_CREATE" : "GROUP_MESSAGE_CREATE"),
                "conn-1", "bot-1", "event-1");
        clock.advance(5_000);
        if (mentioned && text.isBlank()) { bot.onUnrecognized(event); return; } // 宿主先发认人事件
        int before = sent.size();
        bot.onEvent(event);
        for (int i = 0; i < 200 && sent.size() == before; i++) Thread.sleep(20);
    }

    @Test
    void aCommandWithoutMentionIsAnsweredForTheRecognisedPlayer() throws Exception {
        say("我的背包", false, "20077");
        assertEquals(Optional.of(77L), links.owner(who));
        assertEquals(1, sent.size());
        assertFalse(sent.getFirst().contains("还没认出"), sent.getFirst());
    }

    @Test
    void withoutProofTheHintIsSentOnce() throws Exception {
        say("我的背包", false);
        assertTrue(links.owner(who).isEmpty());
        assertEquals(1, sent.size());
        assertTrue(sent.getFirst().contains("还没认出"), sent.getFirst());
        say("我的背包", false, "20077", "20088");
        assertTrue(links.owner(who).isEmpty(), "两个人同时说了同样的话");
    }

    @Test
    void mentioningTheBotWithoutWordsIsEnough() throws Exception {
        say(" ", true, "20077", "20088");
        assertTrue(links.owner(who).isEmpty(), "两个人同时只 @ 了机器人");
        clock.advance(30_000);
        say(" ", true, "20077");
        assertEquals(Optional.of(77L), links.owner(who));
    }

    @Test
    void ordinaryChatIsNeitherDelayedNorRecognised() throws Exception {
        say("今天我的背包满了", false, "20077");
        assertTrue(links.owner(who).isEmpty());
        assertTrue(sent.isEmpty());
    }

    @Test
    void aCodeFromTheRegisteredQqWorksAtOnceEvenWhenThatQqHasTwoAccounts() throws Exception {
        legacy("78", "20077");
        links.issue(77L, false);
        say("604817", true, "20077");
        assertEquals(Optional.of(77L), links.owner(who));
        assertFalse(links.waiting(who));
        assertTrue(sent.getLast().contains("现在就能用"), sent.getLast());
    }

    @Test
    void aCodeFromAnotherQqStillWaits() throws Exception {
        links.issue(77L, false);
        say("604817", true, "20099");
        assertTrue(links.waiting(who));
        assertTrue(sent.getLast().contains("24 小时后可用"), sent.getLast());
        say("我的背包", false, "20099");
        assertFalse(sent.getLast().contains("还没认出"), sent.getLast());
    }

    @Test
    void triggersAreSharedWithTheListener() throws Exception {
        var words = Files.readAllLines(dir.resolve("qq-triggers.txt"));
        assertTrue(words.contains("我的背包") && words.contains("绑定"), words.toString());
    }
}
