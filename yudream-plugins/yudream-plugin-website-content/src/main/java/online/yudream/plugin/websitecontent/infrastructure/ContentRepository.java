package online.yudream.plugin.websitecontent.infrastructure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.websitecontent.domain.ContentKind;

/** The only persistence adapter. All collections are scoped by the host's plugin document SPI. */
public final class ContentRepository {
    private final PluginDocumentStore documents;

    public ContentRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> find(ContentKind kind, String id) {
        return documents.findById(kind.collection(), id);
    }

    public void insertPrechecked(ContentKind kind, String id, Map<String, Object> record) {
        // SPI save is an upsert, not insert-if-absent. The service serializes all writes and rechecks absence.
        documents.save(kind.collection(), id, record);
    }

    public void delete(ContentKind kind, String id) {
        documents.delete(kind.collection(), id);
    }

    public List<Map<String, Object>> page(ContentKind kind, int page, int size) {
        return documents.findAll(kind.collection(), page, size);
    }

    public long count(ContentKind kind) {
        return documents.count(kind.collection());
    }

    public List<Map<String, Object>> all(ContentKind kind) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> batch = page(kind, page, 100);
            result.addAll(batch);
            if (batch.size() < 100) return result;
        }
    }
}
