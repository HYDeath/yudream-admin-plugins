package online.yudream.base.plugin.invitation.api;

import java.util.List;
import java.util.Map;

/** 邀请关系只能由被邀请人提交邀请码建立，这里不提供按用户 ID 建立关系的方法。奖励由 reward-delivery 按达标的关系发放。 */
public interface InvitationApi {
    /** @param legacy 旧官网导入的关系，每人奖励在旧站已经发过 */
    record Relation(String inviterUserId, String inviteeUserId, String inviteeName, String status, long playMs, long boundAt, long qualifiedAt, boolean legacy) {
        public boolean qualified() { return "QUALIFIED".equals(status); }
    }
    /**
     * 游戏服上报被邀请人的累计在线时长。只计算填写邀请码之后增加的部分：每个来源第一次上报只记起点。
     *
     * @param source 时长的来源（哪台服的哪个角色），各自累计互不影响
     */
    void reportOnline(String inviteeUserId, String source, long totalMs);
    Map<String, Object> summary(String userId);
    /** 该玩家作为邀请人的全部有效关系；同一被邀请人有多条旧关系时，只算生效的那一条。 */
    List<Relation> relations(String userId);
    /** 这个时间之后有好友达标的邀请人。只记在内存里，重启后由玩家进服时补查。 */
    List<String> recentlyQualified(long since);
    /** 邀请码；还没有资格时为空串。 */
    String code(String userId);
    /** 邀请人的游戏 ID；没有时为空串。 */
    String inviterName(String userId);
    /** 达标所需的在线时长。 */
    long qualifyMs();
}
