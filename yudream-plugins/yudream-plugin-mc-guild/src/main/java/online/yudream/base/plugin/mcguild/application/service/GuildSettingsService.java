package online.yudream.base.plugin.mcguild.application.service;

import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;

/** 配置读写：全部术语、开关与同步周期都存文档存储，后台可改，不需要重载插件。 */
public class GuildSettingsService {

    private final GuildRepository repository;
    private volatile GuildSettings cached;

    public GuildSettingsService(GuildRepository repository) {
        this.repository = repository;
    }

    public GuildSettings settings() {
        GuildSettings current = cached;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (cached == null) {
                cached = repository.findSettings().orElseGet(GuildSettings::defaults);
            }
            return cached;
        }
    }

    /** 保存并让缓存失效；返回归一化后的实际生效配置。 */
    public synchronized GuildSettings save(GuildSettings settings) {
        GuildSettings next = settings == null ? GuildSettings.defaults() : settings;
        repository.saveSettings(next);
        cached = next;
        return next;
    }

    /** 宿主热重载或外部修改后丢弃缓存。 */
    public synchronized void invalidate() {
        cached = null;
    }
}
