package online.yudream.base.plugin.accountrisk.infrastructure;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.Map;
import java.util.Optional;

public final class RiskRepository {
    public static final String DECISIONS = "risk_decisions";
    private final PluginDocumentStore documents;

    public RiskRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> find(String userId) {
        return documents.findById(DECISIONS, userId);
    }

    public void save(String userId, Map<String, Object> document) {
        documents.save(DECISIONS, userId, document);
    }
}
