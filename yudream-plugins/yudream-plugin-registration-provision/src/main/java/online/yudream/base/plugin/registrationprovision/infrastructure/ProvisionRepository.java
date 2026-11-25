package online.yudream.base.plugin.registrationprovision.infrastructure;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import java.util.Map;
import java.util.Optional;

public final class ProvisionRepository {
    public static final String OPERATIONS = "provision_operations";
    private final PluginDocumentStore documents;
    public ProvisionRepository(PluginDocumentStore documents) { this.documents = documents; }
    public Optional<Map<String,Object>> find(String id) { return documents.findById(OPERATIONS, id); }
    public void save(String id, Map<String,Object> doc) { documents.save(OPERATIONS, id, doc); }
}
