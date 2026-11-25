package online.yudream.base.plugin.polls.infrastructure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.polls.domain.Poll;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** 投票主记录仓储。列表按 createdAt 倒序，草稿与终态由服务层过滤。 */
public final class PollRepository extends AbstractDocumentRepository<Poll> {
    public static final String COLLECTION = "polls";

    private static final Comparator<Poll> ORDER = Comparator
            .comparingLong(Poll::createdAt)
            .reversed()
            .thenComparing(Poll::id, Comparator.reverseOrder());

    public PollRepository(PluginDocumentStore documents) {
        super(documents, COLLECTION);
    }

    public void save(Poll poll) {
        save(poll.id(), poll, Poll::toDoc);
    }

    public Optional<Poll> findById(String id) {
        return findDoc(id).map(Poll::fromDoc).map(poll -> {
            // 文档存储不保证 _id 回填到 body，这里补回，避免 fromDoc 得到空 id
            return poll.id().isEmpty() ? rebind(poll, id) : poll;
        });
    }

    private static Poll rebind(Poll poll, String id) {
        return new Poll(id, poll.title(), poll.description(), poll.type(), poll.status(),
                poll.startAt(), poll.endAt(), poll.allowRevote(), poll.showResultsBeforeEnd(),
                poll.showVoterNames(), poll.minServerDays(), poll.maxInactiveDays(), poll.source(),
                poll.sourceLabel(), poll.tagColor(), poll.proposalId(), poll.options(),
                poll.totalVotes(), poll.participantCount(), poll.createdAt(), poll.updatedAt(),
                poll.version());
    }

    /** 条件保存：仅当文档的 version 不超过期望值时才写入（宿主不支持时返回 false）。 */
    public boolean saveIfVersionAtMost(Poll poll, long expectedVersion) {
        return documents().updateIfFieldAtMost(COLLECTION, poll.id(), "version", expectedVersion, poll.toDoc());
    }

    public List<Poll> listAll() {        List<Poll> polls = new ArrayList<>();
        for (var doc : scanAllDocs()) {
            Poll poll = Poll.fromDoc(doc);
            Object docId = doc.get("id");
            if (docId == null) {
                docId = doc.get("_id");
            }
            polls.add(poll.id().isEmpty() && docId != null ? rebind(poll, String.valueOf(docId)) : poll);
        }
        polls.sort(ORDER);
        return polls;
    }
}
