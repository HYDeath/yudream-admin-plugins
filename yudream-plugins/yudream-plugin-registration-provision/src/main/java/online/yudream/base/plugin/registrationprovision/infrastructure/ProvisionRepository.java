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
    /** 游戏登录停用前快照（按档案 UUID）：重新开通时恢复 premiumId / skinId。 */
    public static final String GAME_LOCKS = "provision_game_locks";
    public Optional<Map<String,Object>> findLock(String uuid) { return documents.findById(GAME_LOCKS, uuid); }
    public void saveLock(String uuid, Map<String,Object> doc) { documents.save(GAME_LOCKS, uuid, doc); }
    public void deleteLock(String uuid) { documents.delete(GAME_LOCKS, uuid); }
    /** 停用中的小号是否已让出名额：只有退群停用的仍占用（没有停用记录的是旧版解绑）。 */
    public boolean slotFreed(String uuid) {
        return findLock(uuid).map(lock -> !"qq-group-leave".equals(lock.get("reason"))).orElse(true);
    }
}
