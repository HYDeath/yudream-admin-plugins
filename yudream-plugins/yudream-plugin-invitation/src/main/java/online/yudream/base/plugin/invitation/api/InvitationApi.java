package online.yudream.base.plugin.invitation.api;

import java.util.List;
import java.util.Map;

/** 邀请关系只能由被邀请人提交邀请码建立，这里不提供按用户 ID 建立关系的方法。 */
public interface InvitationApi {
    record Relation(String inviterUserId, String inviteeUserId, String status, long playMs, long qualifiedAt) {}

    void reportPlaytime(String inviteeUserId, long playMs);

    Map<String, Object> summary(String userId);

    List<Relation> relations(String userId);
}
