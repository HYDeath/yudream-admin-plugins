package online.yudream.base.plugin.mcguild.domain.repo;

import java.util.List;
import java.util.Optional;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.aggregate.GuildBinding;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.SyncState;

/** 公会快照、设置、绑定与同步状态的持久化契约（实现落在宿主文档存储）。 */
public interface GuildRepository {

    Optional<GuildSettings> findSettings();

    void saveSettings(GuildSettings settings);

    Optional<Guild> findGuild(String guildId);

    /** 全量公会快照；宿主文档存储单页上限 200，实现内部翻页。 */
    List<Guild> findAllGuilds();

    /**
     * 全量替换公会快照：写入新快照并删除本次快照里已不存在的公会。
     * 返回删除的条目数，便于同步结果报告。
     */
    int replaceAllGuilds(List<Guild> guilds);

    void saveGuild(Guild guild);

    Optional<SyncState> findSyncState();

    void saveSyncState(SyncState state);

    Optional<GuildBinding> findBinding(String userId);

    List<GuildBinding> findBindings(String status, int page, int size);

    long countBindings(String status);

    List<GuildBinding> findAllBindings();

    void saveBinding(GuildBinding binding);
}
