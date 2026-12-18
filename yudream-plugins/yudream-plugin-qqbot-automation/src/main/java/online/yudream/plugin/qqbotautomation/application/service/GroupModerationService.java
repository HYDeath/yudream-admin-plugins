package online.yudream.plugin.qqbotautomation.application.service;

import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.messaging.PluginMessagingConnection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 群管理原语（禁言、入群审批），屏蔽 Milky 与官方 QQ 机器人协议的 API 差异。
 * Milky 直连 set_group_member_mute / accept_group_request；官方走适配器的
 * set_group_ban（restrict_chat_setting）与 set_group_add_request（approval_join_request）。
 */
public class GroupModerationService {

    private final FrameworkServices framework;

    public GroupModerationService(FrameworkServices framework) {
        this.framework = framework;
    }

    public boolean isOfficial(String connectionId) {
        try {
            return framework.messaging().connections().stream()
                    .filter(connection -> connection.id().equals(connectionId))
                    .map(PluginMessagingConnection::protocol)
                    .anyMatch("official"::equals);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 查不到身份时拒绝自动处置；不以正文中的管理员自称作为授权。 */
    public CompletionStage<Void> requireManageable(String connectionId, String groupId, String target, String selfId) {
        if (target.equals(selfId)) throw new IllegalArgumentException("不能处置机器人自己");
        boolean official = framework.messaging().connections().stream()
                .filter(c -> c.id().equals(connectionId)).findFirst()
                .map(c -> "official".equals(c.protocol())).orElseThrow(() -> new IllegalArgumentException("消息连接不存在"));
        var targetInfo = memberInfo(connectionId, groupId, target, official);
        var botInfo = official ? framework.messagingRaw().invoke(connectionId, "get_group_bot_state", Map.of("group_id", groupId))
                : memberInfo(connectionId, groupId, selfId, false);
        return targetInfo.thenCombine(botInfo, (member, bot) -> {
            Map<?, ?> targetMember = member.get("member") instanceof Map<?, ?> m ? m : member;
            if (Boolean.TRUE.equals(targetMember.get("bot"))) throw new IllegalArgumentException("目标为机器人，未自动处置");
            if (!"member".equals(role(member))) throw new IllegalArgumentException("目标为群主、管理员，或成员身份无法确认，未自动处置");
            if (!Set.of("admin", "owner").contains(role(bot))) throw new IllegalArgumentException("无法确认机器人具有群管理权限，未自动处置");
            return (Void) null;
        });
    }

    public CompletionStage<?> kick(String connectionId, String groupId, String userId) {
        if (isOfficial(connectionId)) {
            // 官方群管理按批次移除，单个成员也必须提供成员列表。
            return framework.messagingRaw().invoke(connectionId, "set_group_kick",
                    Map.of("group_id", groupId, "member_openids", List.of(userId), "add_to_member_blacklist", false));
        }
        return framework.messagingRaw().invoke(connectionId, "kick_group_member",
                Map.of("group_id", parseLong(groupId, "群号"), "user_id", parseLong(userId, "成员 QQ"), "reject_add_request", false));
    }

    private CompletionStage<Map<String, Object>> memberInfo(String connection, String group, String user, boolean official) {
        return framework.messagingRaw().invoke(connection, "get_group_member_info", official
                ? Map.of("group_id", group, "user_id", user)
                : Map.of("group_id", parseLong(group, "群号"), "user_id", parseLong(user, "成员 QQ"), "no_cache", true));
    }
    private String role(Map<String, Object> result) {
        Map<?, ?> member = result.get("member") instanceof Map<?, ?> m ? m : result;
        Object role = member.get("member_role"); if (role == null) role = member.get("role");
        return role == null ? "" : role.toString();
    }

    /** 禁言群成员；seconds<=0 表示解除禁言。 */
    public CompletionStage<?> mute(String connectionId, String groupId, String userId, long seconds) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (isOfficial(connectionId)) {
            payload.put("group_id", groupId);
            payload.put("user_id", userId);
            payload.put("duration", seconds);
            return framework.messagingRaw().invoke(connectionId, "set_group_ban", payload);
        }
        // Milky 数值字段要求 int64，字符串 ID 会被拒绝
        payload.put("group_id", parseLong(groupId, "群号"));
        payload.put("user_id", parseLong(userId, "成员 QQ"));
        payload.put("duration", seconds);
        return framework.messagingRaw().invoke(connectionId, "set_group_member_mute", payload);
    }

    /** 官方连接的入群审批；Milky 的审批沿用 accept_group_request/reject_group_request（在 JoinVerificationService）。 */
    public CompletionStage<?> approveJoin(String connectionId, String groupId, String userId, boolean approve) {
        return approveJoin(connectionId, groupId, userId, approve, null);
    }

    public CompletionStage<?> approveJoin(String connectionId, String groupId, String userId, boolean approve, String joinRequestId) {
        return approveJoin(connectionId, groupId, userId, approve, joinRequestId, null);
    }

    /** reason 为拒绝时给申请人看的原因。 */
    public CompletionStage<?> approveJoin(String connectionId, String groupId, String userId, boolean approve, String joinRequestId, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("group_id", groupId);
        payload.put("user_id", userId);
        payload.put("approve", approve);
        payload.put("op", approve ? "approve" : "decline");
        if (joinRequestId != null && !joinRequestId.isBlank()) {
            payload.put("join_request_id", joinRequestId);
            payload.put("request_id", joinRequestId);
        }
        if (!approve) {
            payload.put("reject_reason", reason == null || reason.isBlank() ? "入群验证未通过" : reason);
        }
        return framework.messagingRaw().invoke(connectionId, "set_group_add_request", payload);
    }

    private long parseLong(String value, String name) {
        try {
            return Long.parseLong(value == null ? "" : value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Milky 连接的" + name + "必须是数字：" + value);
        }
    }
}
