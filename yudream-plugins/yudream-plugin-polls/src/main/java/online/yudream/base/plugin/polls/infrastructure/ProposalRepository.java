package online.yudream.base.plugin.polls.infrastructure;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.polls.domain.PollProposal;
import online.yudream.base.plugin.polls.domain.ProposalStatus;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** 玩家提案仓储。 */
public final class ProposalRepository extends AbstractDocumentRepository<PollProposal> {
    public static final String COLLECTION = "poll_proposals";

    private static final Comparator<PollProposal> ORDER = Comparator
            .comparingLong(PollProposal::createdAt)
            .reversed();

    public ProposalRepository(PluginDocumentStore documents) {
        super(documents, COLLECTION);
    }

    public void save(PollProposal proposal) {
        save(proposal.id(), proposal, PollProposal::toDoc);
    }

    public Optional<PollProposal> findById(String id) {
        return findDoc(id).map(PollProposal::fromDoc).map(proposal -> {
            if (!proposal.id().isEmpty()) {
                return proposal;
            }
            return new PollProposal(id, proposal.title(), proposal.description(), proposal.type(),
                    proposal.options(), proposal.proposerId(), proposal.proposerLabel(),
                    proposal.status(), proposal.rejectReason(), proposal.reviewerId(),
                    proposal.reviewedAt(), proposal.createdAt(), proposal.updatedAt());
        });
    }

    public List<PollProposal> listAll() {
        List<PollProposal> proposals = new ArrayList<>();
        for (var doc : scanAllDocs()) {
            PollProposal proposal = PollProposal.fromDoc(doc);
            Object docId = doc.get("_id");
            proposals.add(proposal.id().isEmpty() && docId != null
                    ? new PollProposal(String.valueOf(docId), proposal.title(), proposal.description(),
                    proposal.type(), proposal.options(), proposal.proposerId(), proposal.proposerLabel(),
                    proposal.status(), proposal.rejectReason(), proposal.reviewerId(),
                    proposal.reviewedAt(), proposal.createdAt(), proposal.updatedAt())
                    : proposal);
        }
        proposals.sort(ORDER);
        return proposals;
    }

    public List<PollProposal> listByStatus(ProposalStatus status) {
        if (status == null) {
            return listAll();
        }
        return listAll().stream().filter(proposal -> proposal.status() == status).toList();
    }

    public long countByProposer(String proposerId, ProposalStatus status) {
        return listAll().stream()
                .filter(proposal -> proposerId.equals(proposal.proposerId()) && proposal.status() == status)
                .count();
    }
}
