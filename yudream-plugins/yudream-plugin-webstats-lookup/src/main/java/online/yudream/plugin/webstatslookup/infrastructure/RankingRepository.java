package online.yudream.plugin.webstatslookup.infrastructure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * Snapshot store for the YG-WebStats ranking payload.
 *
 * <p>One collection holds one document per ranking key, plus a meta document for accepted
 * ingest timestamps. The host forces document id = storage key, so the ranking key is
 * restored from the stored field rather than from the id.</p>
 */
public final class RankingRepository {
    public static final String RANKINGS = "rankings";
    public static final String META = "push-meta";
    public static final String META_ID = "current";

    private final PluginDocumentStore documents;

    public RankingRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> ranking(String key) {
        return documents.findById(RANKINGS, key).map(RankingRepository::copy);
    }

    public void saveRanking(String key, Map<String, Object> document) {
        Map<String, Object> stored = new LinkedHashMap<>(document);
        stored.put("key", key);
        documents.save(RANKINGS, key, stored);
    }

    public Optional<Map<String, Object>> meta() {
        return documents.findById(META, META_ID).map(RankingRepository::copy);
    }

    public void saveMeta(Map<String, Object> document) {
        documents.save(META, META_ID, new LinkedHashMap<>(document));
    }

    public List<Map<String, Object>> all() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = documents.findAll(RANKINGS, page, 100);
            batch.stream().map(RankingRepository::copy).forEach(result::add);
            if (batch.size() < 100) return result;
        }
    }

    public long count() {
        return documents.count(RANKINGS);
    }

    private static Map<String, Object> copy(Map<String, Object> row) {
        return new LinkedHashMap<>(row);
    }
}
