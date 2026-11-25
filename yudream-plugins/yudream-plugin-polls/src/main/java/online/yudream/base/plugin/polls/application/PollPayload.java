package online.yudream.base.plugin.polls.application;

import java.util.List;

/**
 * 管理端提交的投票载荷。字段为 null 表示「保持不变」（编辑场景），
 * options 传字符串数组时按数组顺序整体替换（仅在无人投票时允许），
 * 配合 optionIds 可按键改文字（已有投票时）。
 */
public record PollPayload(
        String title,
        String description,
        String type,
        String status,
        List<String> options,
        List<String> optionIds,
        Long startAt,
        Long endAt,
        Boolean allowRevote,
        Boolean showResultsBeforeEnd,
        Boolean showVoterNames,
        Integer minServerDays,
        Integer maxInactiveDays,
        String source,
        String sourceLabel,
        String tagColor,
        String proposalId
) {
}
