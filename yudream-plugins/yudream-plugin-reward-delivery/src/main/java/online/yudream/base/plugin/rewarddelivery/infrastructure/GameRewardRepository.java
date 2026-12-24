package online.yudream.base.plugin.rewarddelivery.infrastructure;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 游戏内奖励账本、礼包和处理记录。账本里一行就是一份奖励，旧官网导入的行状态为 LEGACY。 */
public final class GameRewardRepository {
    public static final String GRANTS = "game_grants", KITS = "game_kits", AUDIT = "game_audit";
    private static final int PAGE = 200;
    private final PluginDocumentStore documents;

    public GameRewardRepository(PluginDocumentStore documents) { this.documents = documents; }

    public Optional<Map<String, Object>> grant(String id) { return documents.findById(GRANTS, id); }

    public List<Map<String, Object>> grantsOf(String owner) { return all(GRANTS, "owner", owner); }

    /** 任意一个占用标识命中就算这份奖励已有记录。keys 是数组字段，按元素匹配。 */
    public boolean taken(List<String> keys) {
        return keys.stream().anyMatch(key -> !documents.findByField(GRANTS, "keys", key, 1, 1).isEmpty());
    }

    public void create(Map<String, Object> grant) { documents.save(GRANTS, String.valueOf(grant.get("id")), grant); }

    /** 修订号一致才写入；被别的请求抢先改过时返回 false。 */
    public boolean update(Map<String, Object> before, Map<String, Object> changes) {
        long revision = ((Number) before.get("revision")).longValue();
        Map<String, Object> next = new LinkedHashMap<>(before);
        next.putAll(changes);
        next.put("revision", revision + 1);
        next.put("updatedAt", System.currentTimeMillis());
        return documents.updateIfFieldAtMost(GRANTS, String.valueOf(before.get("id")), "revision", revision, next);
    }

    public List<Map<String, Object>> grants(String status, int page, int size) { return documents.findByField(GRANTS, "status", status, page, size); }

    public Optional<Map<String, Object>> kit(String key) { return documents.findById(KITS, key); }

    public void saveKit(String key, Map<String, Object> kit) { documents.save(KITS, key, kit); }

    public void audit(String id, Map<String, Object> entry) { documents.save(AUDIT, id, entry); }

    private List<Map<String, Object>> all(String collection, String field, Object value) {
        var out = new java.util.ArrayList<Map<String, Object>>();
        for (int page = 1; ; page++) {
            var rows = documents.findByField(collection, field, value, page, PAGE);
            out.addAll(rows);
            if (rows.size() < PAGE) return out;
        }
    }
}
