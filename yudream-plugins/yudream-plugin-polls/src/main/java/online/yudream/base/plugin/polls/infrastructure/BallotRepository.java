package online.yudream.base.plugin.polls.infrastructure;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.polls.domain.Ballot;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * 票根仓储：一个投票一个文档（id = pollId），投票人明细内嵌在 voters 列表里。
 *
 * <p>这样「一人一票 + 改票」在单个文档内完成，不需要跨文档事务；
 * 单个投票的参与人数上限由设置里的参与风控兜底，不会无限增长。</p>
 */
public final class BallotRepository extends AbstractDocumentRepository<Ballot> {
    public static final String COLLECTION = "poll_ballots";

    public BallotRepository(PluginDocumentStore documents) {
        super(documents, COLLECTION);
    }

    public List<Ballot> listByPoll(String pollId) {
        return findDoc(pollId)
                .map(doc -> {
                    List<Ballot> ballots = new ArrayList<>();
                    for (var item : online.yudream.base.plugin.polls.domain.DocValues.mapList(doc, "voters")) {
                        ballots.add(Ballot.fromDoc(item));
                    }
                    return ballots;
                })
                .orElse(List.of());
    }

    public Optional<Ballot> findByVoter(String pollId, String voterKey) {
        return listByPoll(pollId).stream()
                .filter(ballot -> voterKey.equals(ballot.voterKey()))
                .findFirst();
    }

    /** 整批替换该投票的全部票根（数量受参与人数上限保护，全量重写代价可控）。 */
    public void replaceAll(String pollId, List<Ballot> ballots) {
        List<java.util.Map<String, Object>> voters = new ArrayList<>();
        for (Ballot ballot : ballots) {
            voters.add(ballot.toDoc());
        }
        java.util.Map<String, Object> doc = new java.util.LinkedHashMap<>();
        doc.put("pollId", pollId);
        doc.put("voters", voters);
        doc.put("size", voters.size());
        doc.put("updatedAt", System.currentTimeMillis());
        save(pollId, null, ignored -> doc);
    }

    public void deleteByPoll(String pollId) {
        delete(pollId);
    }
}
