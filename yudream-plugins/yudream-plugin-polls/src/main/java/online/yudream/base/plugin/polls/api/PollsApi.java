package online.yudream.base.plugin.polls.api;

import java.util.List;

/** 只读：给游戏内提醒用。投票功能关闭时都返回空列表。 */
public interface PollsApi {
    record OpenPoll(String id, String title, long startAt, long endAt) {}
    /** 正在进行的投票。 */
    List<OpenPoll> open();
    /** 正在进行、该玩家有资格参加且还没投过的投票。 */
    List<OpenPoll> pending(String userId);
}
