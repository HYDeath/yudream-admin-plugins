package online.yudream.base.plugin.polls.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 投票选项。id 在投票创建时生成且永不变更（编辑已有投票时按 id 匹配改文字），
 * voteCount 是缓存值，权威数据以 {@link Ballot} 为准，重算时覆盖。
 */
public record PollOption(String id, String text, int order, long voteCount) {

    public Map<String, Object> toDoc() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id == null ? "" : id);
        doc.put("text", text == null ? "" : text);
        doc.put("order", order);
        doc.put("voteCount", voteCount);
        return doc;
    }

    public static PollOption fromDoc(Map<String, Object> doc) {
        return new PollOption(
                DocValues.strOr(doc, "id", ""),
                DocValues.strOr(doc, "text", ""),
                DocValues.integer(doc, "order"),
                DocValues.lng(doc, "voteCount"));
    }

    public static List<Map<String, Object>> toDocs(List<PollOption> options) {
        List<Map<String, Object>> docs = new ArrayList<>();
        for (PollOption option : options) {
            docs.add(option.toDoc());
        }
        return docs;
    }

    public static List<PollOption> fromDocs(List<Map<String, Object>> docs) {
        List<PollOption> options = new ArrayList<>();
        for (Map<String, Object> doc : docs) {
            options.add(fromDoc(doc));
        }
        return options;
    }
}
