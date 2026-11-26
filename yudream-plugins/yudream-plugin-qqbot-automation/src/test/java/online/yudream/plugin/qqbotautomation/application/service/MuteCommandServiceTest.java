package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.command.PluginCommandContext;
import online.yudream.plugin.qqbotautomation.application.dto.MuteLevel;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class MuteCommandServiceTest {
    @Test void officialMentionUsesConfiguredLevelInTheCurrentGroupAndKeepsReplyCredentials() {
        var f = new ModerationTestSupport(); f.commandPolicy();
        try (var commands = f.commands()) {
            commands.handle(new PluginCommandContext(f.event("group", "m1", List.of("bot", "target-openid")), "禁言", List.of("<@target-openid>", "2"), 1L));
        }
        assertEquals(1, f.invocations.size());
        var call = f.invocations.getFirst();
        assertEquals("set_group_ban", call.method());
        assertEquals("777", call.payload().get("group_id"));
        assertEquals("target-openid", call.payload().get("user_id"));
        long seconds = (long) call.payload().get("duration");
        assertTrue(seconds >= 10 && seconds <= 20);
        assertEquals("m1", f.messages.getFirst().content().referrer().get("msg_id"));
        assertEquals("SENT", f.documents.findAll("mute-command-audit", 1, 10).getFirst().get("status"));
    }

    @Test void milkyAcceptsQqAndDefaultsToLevelOneWithoutLosingPrecision() {
        var f = new ModerationTestSupport(); f.official = false; f.commandPolicy();
        try (var commands = f.commands()) {
            commands.handle(new PluginCommandContext(f.event("group", "m1", List.of()), "禁言", List.of("12345678901"), 1L));
        }
        var call = f.invocations.getFirst();
        assertEquals("set_group_member_mute", call.method());
        assertEquals(12345678901L, call.payload().get("user_id"));
        assertEquals(7L, call.payload().get("duration"));
    }

    @Test void rejectsUnboundPrivateAmbiguousSelfAndUnconfiguredTargets() {
        var f = new ModerationTestSupport(); f.commandPolicy();
        try (var commands = f.commands()) {
            commands.handle(new PluginCommandContext(f.event("group", "a", List.of("target")), "禁言", List.of(), null));
            commands.handle(new PluginCommandContext(f.event("c2c", "b", List.of("target")), "禁言", List.of(), 1L));
            commands.handle(new PluginCommandContext(f.event("group", "c", List.of("target", "other")), "禁言", List.of(), 1L));
            commands.handle(new PluginCommandContext(f.event("group", "d", List.of("operator")), "禁言", List.of(), 1L));
            commands.handle(new PluginCommandContext(f.event("group", "e", List.of("target")), "禁言", List.of("9"), 1L));
            commands.handle(new PluginCommandContext(f.event("group", "f", List.of()), "禁言", List.of("12345", "1"), 1L));
        }
        assertTrue(f.invocations.isEmpty()); assertEquals(6, f.messages.size());
    }

    @Test void disabledGroupDoesNotExecuteAndFailuresNeverReportSuccess() {
        var f = new ModerationTestSupport();
        try (var commands = f.commands()) {
            commands.handle(new PluginCommandContext(f.event("group", "a", List.of("target")), "禁言", List.of(), 1L));
            assertTrue(f.invocations.isEmpty());
            f.commandPolicy();
            f.raw = (m, p) -> CompletableFuture.failedFuture(new IllegalStateException("机器人不是群管理员"));
            commands.handle(new PluginCommandContext(f.event("group", "b", List.of("target")), "禁言", List.of(), 1L));
            assertTrue(f.messages.getLast().content().content().contains("禁言失败"));
            assertEquals("FAILED", f.documents.findAll("mute-command-audit", 1, 10).getFirst().get("status"));
        }
    }

    @Test void deduplicatesInFlightMessagesAndCloseCancelsWithoutLateReplies() {
        var f = new ModerationTestSupport(); f.commandPolicy();
        var raw = new CompletableFuture<Map<String, Object>>(); f.raw = (m, p) -> raw;
        var commands = f.commands();
        var command = new PluginCommandContext(f.event("group", "a", List.of("target")), "禁言", List.of(), 1L);
        commands.handle(command); commands.handle(command);
        assertEquals(1, f.invocations.size());
        commands.close(); assertTrue(raw.isCancelled());
        commands.handle(command); assertTrue(f.messages.isEmpty());
    }

    @Test void rangesRejectZeroInversionAndBeyondProtocolLimit() {
        assertThrows(IllegalArgumentException.class, () -> new MuteLevel(0, 1, 2));
        assertThrows(IllegalArgumentException.class, () -> new MuteLevel(1, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> new MuteLevel(1, 10, 9));
        assertThrows(IllegalArgumentException.class, () -> new MuteLevel(1, 1, MuteLevel.MAX_SECONDS + 1));
        assertEquals(MuteLevel.MAX_SECONDS, new MuteLevel(1, MuteLevel.MAX_SECONDS, MuteLevel.MAX_SECONDS).randomSeconds());
    }
}
