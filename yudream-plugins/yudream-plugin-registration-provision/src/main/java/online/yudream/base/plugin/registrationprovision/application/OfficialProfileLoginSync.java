package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.ProvisionRepository;
import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.skin.api.PluginOfficialProfileSync;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 正版角色 → YGLogin 共享登录库同步（Microsoft 登录 / 正版改名）。
 *
 * <p>已为官方角色开通游戏登录时：premiumId 写入官方 UUID（YGLogin 据此识别正版、按 premiumId 找回改名后的档案），
 * 角色名跟随官方改名同步到 user_profiles.lastNickname 与官网主号/小号映射，进服 UUID（uniqueId）不变。
 * 与 BUG-011/012 相同的名称守卫：新名称已是他人游戏档案或官网映射时只报告冲突，不覆盖。</p>
 */
public final class OfficialProfileLoginSync implements PluginOfficialProfileSync {

    /** 共享登录库访问（生产实现为 {@link YgLoginProfiles}；测试替换为内存实现）。 */
    public interface LoginStore {
        boolean configured();

        Optional<String> officialNameConflict(String officialUuid, String name);

        YgLoginProfiles.OfficialSync syncOfficial(String owner, String officialUuid, String name);
    }

    public static LoginStore of(YgLoginProfiles profiles) {
        return new LoginStore() {
            @Override
            public boolean configured() {
                return profiles.configured();
            }

            @Override
            public Optional<String> officialNameConflict(String officialUuid, String name) {
                return profiles.officialNameConflict(officialUuid, name);
            }

            @Override
            public YgLoginProfiles.OfficialSync syncOfficial(String owner, String officialUuid, String name) {
                return profiles.syncOfficial(owner, officialUuid, name);
            }
        };
    }

    private final LoginStore store;
    private final ProvisionRepository repository;

    public OfficialProfileLoginSync(LoginStore store, ProvisionRepository repository) {
        this.store = store;
        this.repository = repository;
    }

    @Override
    public Optional<String> renameConflict(OfficialProfileChange change) {
        if (!store.configured()) return Optional.empty();
        return store.officialNameConflict(change.officialUuid(), change.currentName());
    }

    @Override
    public void apply(OfficialProfileChange change) {
        if (store.configured()) {
            store.syncOfficial(change.ownerId(), change.officialUuid(), change.currentName());
        }
        // 官方角色是主号时，落地记录的主号名也跟随改名（准入判定按角色名 + UUID 核对）。
        repository.find(change.ownerId())
                .filter(record -> plain(String.valueOf(record.get("profileUuid"))).equals(plain(change.officialUuid())))
                .filter(record -> !change.currentName().equals(record.get("profileName")))
                .ifPresent(record -> {
                    Map<String, Object> updated = new LinkedHashMap<>(record);
                    updated.put("profileName", change.currentName());
                    updated.put("updatedAt", System.currentTimeMillis());
                    repository.save(change.ownerId(), updated);
                });
    }

    private static String plain(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }
}
