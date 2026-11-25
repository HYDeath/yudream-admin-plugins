package online.yudream.plugin.litebansquery.infrastructure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/** Persistence is restricted to the host-provided plugin document SPI. */
public final class SnapshotRepository {
    public static final String RECORDS = "history-records";
    public static final String EVIDENCE = "history-evidence";
    public static final String META = "snapshot-meta";
    public static final String META_ID = "current";

    private final PluginDocumentStore documents;

    public SnapshotRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> find(String collection, String key) {
        return documents.findById(collection, key).map(row -> restoreId(collection, row));
    }

    public void save(String collection, String key, Map<String, Object> record) {
        Map<String, Object> stored = new LinkedHashMap<>(record);
        if (!META.equals(collection)) stored.put("legacyRecordId", record.get("id"));
        documents.save(collection, key, stored);
    }

    private static Map<String, Object> restoreId(String collection, Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>(record);
        if (!META.equals(collection)) {
            Object legacyId = result.remove("legacyRecordId");
            if (legacyId != null) {
                result.put("id", String.valueOf(legacyId));
            } else {
                String recoveredId = recoverLegacyId(collection, result.get("id"), result);
                if (recoveredId != null) result.put("id", recoveredId);
            }
        }
        return result;
    }

    private static String recoverLegacyId(String collection, Object storedId, Map<String, Object> record) {
        if (!(storedId instanceof String storageKey)) return null;
        if (RECORDS.equals(collection) && record.get("type") instanceof String type) {
            String prefix = type + ":";
            if (storageKey.startsWith(prefix)) return storageKey.substring(prefix.length());
        }
        if (EVIDENCE.equals(collection)
                && record.get("caseType") instanceof String type
                && record.get("caseId") instanceof String caseId) {
            String prefix = type + ":" + caseId + ":";
            if (storageKey.startsWith(prefix)) return storageKey.substring(prefix.length());
        }
        return null;
    }

    public long count(String collection) {
        return documents.count(collection);
    }

    public List<Map<String, Object>> all(String collection) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = documents.findAll(collection, page, 100);
            batch.stream().map(row -> restoreId(collection, row)).forEach(result::add);
            if (batch.size() < 100) return result;
        }
    }

    public static Map<String, Object> copy(Map<String, Object> value) {
        return new LinkedHashMap<>(value);
    }
}
