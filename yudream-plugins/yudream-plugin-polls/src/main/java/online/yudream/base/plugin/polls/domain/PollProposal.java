package online.yudream.base.plugin.polls.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家提交的投票提案。审核通过时由管理员设定时长并生成正式 {@link Poll}，
 * 提案本身保留审核痕迹（审核人、时间、驳回原因），不与投票记录互相双写。
 */
public record PollProposal(
        String id,
        String title,
        String description,
        PollType type,
        List<String> options,
        String proposerId,
        String proposerLabel,
        ProposalStatus status,
        String rejectReason,
        String reviewerId,
        long reviewedAt,
        long createdAt,
        long updatedAt
) {
    public PollProposal {
        options = options == null ? List.of() : List.copyOf(options);
        title = title == null ? "" : title;
        description = description == null ? "" : description;
        type = type == null ? PollType.SINGLE : type;
        status = status == null ? ProposalStatus.PENDING : status;
        rejectReason = rejectReason == null ? "" : rejectReason;
        proposerId = proposerId == null ? "" : proposerId;
        proposerLabel = proposerLabel == null ? "" : proposerLabel;
        reviewerId = reviewerId == null ? "" : reviewerId;
    }

    public Map<String, Object> toDoc() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("title", title);
        doc.put("description", description);
        doc.put("type", type.code());
        doc.put("options", options);
        doc.put("proposerId", proposerId);
        doc.put("proposerLabel", proposerLabel);
        doc.put("status", status.code());
        doc.put("rejectReason", rejectReason);
        doc.put("reviewerId", reviewerId);
        doc.put("reviewedAt", reviewedAt);
        doc.put("createdAt", createdAt);
        doc.put("updatedAt", updatedAt);
        return doc;
    }

    public static PollProposal fromDoc(Map<String, Object> doc) {
        return new PollProposal(
                DocValues.strOr(doc, "id", ""),
                DocValues.strOr(doc, "title", ""),
                DocValues.strOr(doc, "description", ""),
                PollType.fromDoc(DocValues.str(doc, "type")),
                DocValues.stringList(doc, "options"),
                DocValues.strOr(doc, "proposerId", ""),
                DocValues.strOr(doc, "proposerLabel", ""),
                ProposalStatus.fromDoc(DocValues.str(doc, "status")),
                DocValues.strOr(doc, "rejectReason", ""),
                DocValues.strOr(doc, "reviewerId", ""),
                DocValues.lng(doc, "reviewedAt"),
                DocValues.lng(doc, "createdAt"),
                DocValues.lng(doc, "updatedAt"));
    }
}
