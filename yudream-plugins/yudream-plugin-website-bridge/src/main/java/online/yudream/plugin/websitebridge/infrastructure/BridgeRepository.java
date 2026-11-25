package online.yudream.plugin.websitebridge.infrastructure;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

/**
 * Storage for the three legacy website surfaces that have no owning plugin: site status,
 * the staff wall roster and the build gallery.
 *
 * <p>Status is a single live document; roster and gallery are imported collections. The host
 * forces document id = storage key, so business ids are restored from {@code legacyRecordId}.</p>
 */
public final class BridgeRepository {
    public static final String ROSTER = "staff-groups";
    public static final String GALLERY = "build-items";
    public static final String META = "import-meta";
    public static final String META_ID = "current";

    private final PluginDocumentStore documents;

    public BridgeRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public List<Map<String, Object>> all(String collection) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = documents.findAll(collection, page, 100);
            batch.stream().map(BridgeRepository::restoreId).forEach(result::add);
            if (batch.size() < 100) return result;
        }
    }

    public Optional<Map<String, Object>> find(String collection, String id) {
        return documents.findById(collection, id).map(BridgeRepository::restoreId);
    }

    public void save(String collection, String id, Map<String, Object> record) {
        Map<String, Object> stored = new LinkedHashMap<>(record);
        stored.put("legacyRecordId", id);
        documents.save(collection, id, stored);
    }

    public long count(String collection) {
        return documents.count(collection);
    }

    public Optional<Map<String, Object>> meta() {
        return documents.findById(META, META_ID).map(row -> new LinkedHashMap<>(row));
    }

    public void saveMeta(Map<String, Object> meta) {
        documents.save(META, META_ID, new LinkedHashMap<>(meta));
    }

    private static Map<String, Object> restoreId(Map<String, Object> record) {
        Map<String, Object> result = new LinkedHashMap<>(record);
        Object legacy = result.remove("legacyRecordId");
        if (legacy != null) result.put("id", String.valueOf(legacy));
        return result;
    }
}
