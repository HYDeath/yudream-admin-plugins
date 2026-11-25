package online.yudream.base.plugin.polls.interfaces.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.polls.domain.Ballot;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.polls.domain.PollOption;
import online.yudream.base.plugin.polls.domain.PollProposal;

/** 视图装配：公开视图隐藏投票人身份，管理视图带审计字段。 */
public final class Views {
    private Views() {
    }

    public static Map<String, Object> summaryView(Poll poll, boolean accepting) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", poll.id());
        view.put("title", poll.title());
        view.put("description", poll.description());
        view.put("type", poll.type().code());
        view.put("status", poll.status().code());
        view.put("startAt", poll.startAt());
        view.put("endAt", poll.endAt());
        view.put("allowRevote", poll.allowRevote());
        view.put("showResultsBeforeEnd", poll.showResultsBeforeEnd());
        view.put("showVoterNames", poll.showVoterNames());
        view.put("minServerDays", poll.minServerDays());
        view.put("maxInactiveDays", poll.maxInactiveDays());
        view.put("source", poll.source());
        view.put("sourceLabel", poll.sourceLabel());
        view.put("tagColor", poll.tagColor());
        view.put("proposalId", poll.proposalId());
        view.put("optionCount", poll.options().size());
        view.put("totalVotes", poll.totalVotes());
        view.put("participantCount", poll.participantCount());
        view.put("accepting", accepting);
        view.put("createdAt", poll.createdAt());
        view.put("updatedAt", poll.updatedAt());
        return view;
    }

    public static Map<String, Object> detailView(Poll poll, boolean accepting, boolean revealCounts,
                                                 List<String> myOptionIds) {
        Map<String, Object> view = summaryView(poll, accepting);
        List<Map<String, Object>> options = new ArrayList<>();
        for (PollOption option : poll.options()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", option.id());
            item.put("text", option.text());
            item.put("order", option.order());
            item.put("voteCount", revealCounts ? option.voteCount() : -1);
            options.add(item);
        }
        view.put("options", options);
        view.put("myOptionIds", myOptionIds == null ? List.of() : myOptionIds);
        return view;
    }

    public static Map<String, Object> resultsView(Poll poll, List<PollOption> options) {
        long total = options.stream().mapToLong(PollOption::voteCount).sum();
        List<Map<String, Object>> results = new ArrayList<>();
        for (PollOption option : options) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", option.id());
            item.put("optionId", option.id());
            item.put("optionText", option.text());
            item.put("voteCount", option.voteCount());
            item.put("percentage", total == 0 ? "0.00"
                    : String.format(java.util.Locale.ROOT, "%.2f", option.voteCount() * 100.0 / total));
            results.add(item);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("results", results);
        view.put("totalVotes", total);
        view.put("participantCount", poll.participantCount());
        return view;
    }

    public static Map<String, Object> voterView(Ballot ballot, String voterLabel) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("voterLabel", voterLabel == null ? "" : voterLabel);
        view.put("optionIds", ballot.optionIds());
        view.put("createdAt", ballot.createdAt());
        view.put("updatedAt", ballot.updatedAt());
        return view;
    }

    public static Map<String, Object> proposalView(PollProposal proposal) {
        return proposalView(proposal, proposal.proposerLabel());
    }

    /**
     * 提案视图。proposerLabel 由调用方解析后传入：文档里只存 userId，
     * 展示名在读取时按当前昵称解析，用户改名后历史提案自动跟随。
     */
    public static Map<String, Object> proposalView(PollProposal proposal, String proposerLabel) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", proposal.id());
        view.put("title", proposal.title());
        view.put("description", proposal.description());
        view.put("type", proposal.type().code());
        view.put("options", proposal.options());
        view.put("proposerId", proposal.proposerId());
        view.put("proposerLabel", proposerLabel == null ? "" : proposerLabel);
        view.put("status", proposal.status().code());
        view.put("rejectReason", proposal.rejectReason());
        view.put("reviewedAt", proposal.reviewedAt());
        view.put("createdAt", proposal.createdAt());
        return view;
    }
}
