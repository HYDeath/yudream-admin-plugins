package online.yudream.base.plugin.polls.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 投票主记录。选项内嵌在本文档里（不下发跨集合写），保证「改选项 + 改计数」是一次单文档更新。
 *
 * <p>startAt / endAt 为 0 表示不限；时间统一用 epoch 毫秒，避免时区解析差异。
 * version 用于并发提交时的乐观锁（{@link online.yudream.base.plugin.spi.system.storage.PluginDocumentStore#updateIfFieldAtMost}）。</p>
 */
public record Poll(
        String id,
        String title,
        String description,
        PollType type,
        PollStatus status,
        long startAt,
        long endAt,
        boolean allowRevote,
        boolean showResultsBeforeEnd,
        boolean showVoterNames,
        int minServerDays,
        int maxInactiveDays,
        String source,
        String sourceLabel,
        String tagColor,
        String proposalId,
        List<PollOption> options,
        long totalVotes,
        long participantCount,
        long createdAt,
        long updatedAt,
        long version
) {
    public static final String SOURCE_OFFICIAL = "official";
    public static final String SOURCE_PLAYER = "player";

    public Poll {
        options = options == null ? List.of() : List.copyOf(options);
        source = source == null || source.isBlank() ? SOURCE_OFFICIAL : source;
        sourceLabel = sourceLabel == null ? "" : sourceLabel;
        tagColor = tagColor == null ? "" : tagColor;
        proposalId = proposalId == null ? "" : proposalId;
        title = title == null ? "" : title;
        description = description == null ? "" : description;
        type = type == null ? PollType.SINGLE : type;
        status = status == null ? PollStatus.ACTIVE : status;
    }

    public Map<String, Object> toDoc() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("title", title);
        doc.put("description", description);
        doc.put("type", type.code());
        doc.put("status", status.code());
        doc.put("startAt", startAt);
        doc.put("endAt", endAt);
        doc.put("allowRevote", allowRevote);
        doc.put("showResultsBeforeEnd", showResultsBeforeEnd);
        doc.put("showVoterNames", showVoterNames);
        doc.put("minServerDays", minServerDays);
        doc.put("maxInactiveDays", maxInactiveDays);
        doc.put("source", source);
        doc.put("sourceLabel", sourceLabel);
        doc.put("tagColor", tagColor);
        doc.put("proposalId", proposalId);
        doc.put("options", PollOption.toDocs(options));
        doc.put("totalVotes", totalVotes);
        doc.put("participantCount", participantCount);
        doc.put("createdAt", createdAt);
        doc.put("updatedAt", updatedAt);
        doc.put("version", version);
        return doc;
    }

    public static Poll fromDoc(Map<String, Object> doc) {
        return new Poll(
                DocValues.strOr(doc, "id", ""),
                DocValues.strOr(doc, "title", ""),
                DocValues.strOr(doc, "description", ""),
                PollType.fromDoc(DocValues.str(doc, "type")),
                PollStatus.fromDoc(DocValues.str(doc, "status")),
                DocValues.lng(doc, "startAt"),
                DocValues.lng(doc, "endAt"),
                DocValues.bool(doc, "allowRevote", false),
                DocValues.bool(doc, "showResultsBeforeEnd", true),
                DocValues.bool(doc, "showVoterNames", false),
                DocValues.integer(doc, "minServerDays"),
                DocValues.integer(doc, "maxInactiveDays"),
                DocValues.strOr(doc, "source", SOURCE_OFFICIAL),
                DocValues.strOr(doc, "sourceLabel", ""),
                DocValues.strOr(doc, "tagColor", ""),
                DocValues.strOr(doc, "proposalId", ""),
                PollOption.fromDocs(DocValues.mapList(doc, "options")),
                DocValues.lng(doc, "totalVotes"),
                DocValues.lng(doc, "participantCount"),
                DocValues.lng(doc, "createdAt"),
                DocValues.lng(doc, "updatedAt"),
                DocValues.lng(doc, "version"));
    }

    /** 时间窗内且状态为 ACTIVE 才可参与。 */
    public boolean acceptingVotes(long now) {
        if (status != PollStatus.ACTIVE) {
            return false;
        }
        if (startAt > 0 && now < startAt) {
            return false;
        }
        return endAt <= 0 || now <= endAt;
    }

    /** 到点结束（仅时间判定，不含管理员手动关闭）。 */
    public boolean expired(long now) {
        return endAt > 0 && now > endAt;
    }

    public Poll withOptions(List<PollOption> newOptions) {
        return new Poll(id, title, description, type, status, startAt, endAt, allowRevote,
                showResultsBeforeEnd, showVoterNames, minServerDays, maxInactiveDays, source,
                sourceLabel, tagColor, proposalId, newOptions, totalVotes, participantCount,
                createdAt, updatedAt, version);
    }

    public Poll withCounters(List<PollOption> newOptions, long newTotalVotes, long newParticipants, long newUpdatedAt) {
        return new Poll(id, title, description, type, status, startAt, endAt, allowRevote,
                showResultsBeforeEnd, showVoterNames, minServerDays, maxInactiveDays, source,
                sourceLabel, tagColor, proposalId, newOptions, newTotalVotes, newParticipants,
                createdAt, newUpdatedAt, version + 1);
    }

    public List<String> optionIds() {
        List<String> ids = new ArrayList<>();
        for (PollOption option : options) {
            ids.add(option.id());
        }
        return ids;
    }
}
