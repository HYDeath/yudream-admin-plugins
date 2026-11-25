package online.yudream.plugin.marriagelookup.infrastructure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * Persistence restricted to the host document SPI.
 *
 * <p>The host forces the document id to the storage key on save, so the original
 * business id is preserved in {@code legacyRecordId} and restored on read.</p>
 */
public final class MarriageRepository {
    public static final String MARRIAGES = "marriages";
    public static final String GIFTS = "gifts";
    public static final String DIVORCES = "divorces";
    public static final String META = "snapshot-meta";
    public static final String META_ID = "current";

    private final PluginDocumentStore documents;

    public MarriageRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> find(String collection, String key) {
        return documents.findById(collection, key).map(row -> restoreId(collection, row));
    }

    public void save(String collection, String key, Map<String, Object> record) {
        Map<String, Object> stored = new LinkedHashMap<>(record);
        if (!META.equals(collection)) {
            stored.put("legacyRecordId", String.valueOf(record.get("id")));
        }
        documents.save(collection, key, stored);
    }

    public List<Map<String, Object>> all(String collection) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = documents.findAll(collection, page, 100);
            batch.stream().map(row -> restoreId(collection, row)).forEach(result::add);
            if (batch.size() < 100) return result;
        }
    }

    public long count(String collection) {
        return documents.count(collection);
    }

    private static Map<String, Object> restoreId(String collection, Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>(record);
        if (META.equals(collection)) return result;
        Object legacyId = result.remove("legacyRecordId");
        if (legacyId != null) {
            result.put("id", String.valueOf(legacyId));
        } else {
            // Records written by an earlier revision keep the storage key as id.
            String recovered = recoverLegacyId(collection, result.get("id"));
            if (recovered != null) result.put("id", recovered);
        }
        return result;
    }

    private static String recoverLegacyId(String collection, Object storedId) {
        if (!(storedId instanceof String key)) return null;
        int marker = key.lastIndexOf(':');
        return marker >= 0 && marker + 1 < key.length() ? key.substring(marker + 1) : key;
    }
}
