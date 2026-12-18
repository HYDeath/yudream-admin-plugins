package online.yudream.base.plugin.invitation.infrastructure;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class InvitationRepository {
    /** 文档 ID：新关系为 invitee:&lt;被邀请人&gt;（天然一人一条），旧关系为 邀请人:被邀请人。 */
    private static final String RELATIONS = "invitation_relations";
    /** 文档 ID 为归一化邀请码，只记录占用者；是否有效以占用者的玩家文档为准。 */
    private static final String CODES = "invitation_codes";
    /** 文档 ID 为用户 ID：当前码、上一个码及其保留期。 */
    private static final String PLAYERS = "invitation_players";
    private static final int PAGE = 100;

    private final PluginDocumentStore documents;

    public InvitationRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public List<Map<String, Object>> relations() {
        List<Map<String, Object>> all = new ArrayList<>();
        for (int page = 1; ; page++) {
            var batch = documents.findAll(RELATIONS, page, PAGE);
            all.addAll(batch);
            if (batch.size() < PAGE) return all;
        }
    }

    public List<Map<String, Object>> relationsByInvitee(String userId) {
        return relationsBy("inviteeUserId", userId);
    }

    public List<Map<String, Object>> relationsByInviter(String userId) {
        return relationsBy("inviterUserId", userId);
    }

    private List<Map<String, Object>> relationsBy(String field, String userId) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (int page = 1; ; page++) {
            var batch = documents.findByField(RELATIONS, field, userId, page, PAGE);
            all.addAll(batch);
            if (batch.size() < PAGE) return all;
        }
    }

    public void saveRelation(Map<String, Object> relation) {
        documents.save(RELATIONS, String.valueOf(relation.get("id")), relation);
    }

    public Optional<Map<String, Object>> player(String userId) {
        return documents.findById(PLAYERS, userId);
    }

    public void savePlayer(String userId, Map<String, Object> player) {
        documents.save(PLAYERS, userId, player);
    }

    public Optional<String> codeHolder(String key) {
        return documents.findById(CODES, key).map(row -> String.valueOf(row.get("userId")));
    }

    public void claimCode(String key, String userId) {
        documents.save(CODES, key, Map.of("id", key, "userId", userId, "claimedAt", System.currentTimeMillis()));
    }
}
