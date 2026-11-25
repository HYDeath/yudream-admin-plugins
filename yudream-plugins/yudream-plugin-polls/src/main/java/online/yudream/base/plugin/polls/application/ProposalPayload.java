package online.yudream.base.plugin.polls.application;

import java.util.List;

/** 玩家提交的投票提案载荷。 */
public record ProposalPayload(
        String title,
        String description,
        String type,
        List<String> options
) {
}
