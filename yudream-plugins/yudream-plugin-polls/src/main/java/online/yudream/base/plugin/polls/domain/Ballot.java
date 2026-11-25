package online.yudream.base.plugin.polls.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一名用户在某个投票上的一票。权威投票数据按「投票 → 一名投票人一份」存放，
 * 与 {@link Poll} 的 voteCount 缓存分离：缓存丢了可以由票根重算，票根丢了不可恢复。
 *
 * <p>voteIds 存本次所投选项的选项 ID；改票时整条替换。
 * voterKey 是宿主 userId 的字符串形式，不用 openid：新宿主以系统用户为准。</p>
 */
public record Ballot(
        String pollId,
        String voterKey,
        java.util.List<String> optionIds,
        String voterLabel,
        String ipHash,
        long createdAt,
        long updatedAt
) {
    public Ballot {
        optionIds = optionIds == null ? java.util.List.of() : java.util.List.copyOf(optionIds);
        voterLabel = voterLabel == null ? "" : voterLabel;
        ipHash = ipHash == null ? "" : ipHash;
    }

    public Map<String, Object> toDoc() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("pollId", pollId);
        doc.put("voterKey", voterKey);
        doc.put("optionIds", optionIds);
        doc.put("voterLabel", voterLabel);
        doc.put("ipHash", ipHash);
        doc.put("createdAt", createdAt);
        doc.put("updatedAt", updatedAt);
        return doc;
    }

    public static Ballot fromDoc(Map<String, Object> doc) {
        return new Ballot(
                DocValues.strOr(doc, "pollId", ""),
                DocValues.strOr(doc, "voterKey", ""),
                DocValues.stringList(doc, "optionIds"),
                DocValues.strOr(doc, "voterLabel", ""),
                DocValues.strOr(doc, "ipHash", ""),
                DocValues.lng(doc, "createdAt"),
                DocValues.lng(doc, "updatedAt"));
    }
}
