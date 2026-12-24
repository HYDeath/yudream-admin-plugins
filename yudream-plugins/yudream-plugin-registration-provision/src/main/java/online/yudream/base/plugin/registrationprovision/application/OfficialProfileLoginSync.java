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

        Optional<String> syncOfficial(String owner, String officialUuid, String name);

        /** 含归属的绑定核对；默认退化为仅名称核对。 */
        default Optional<String> officialBindConflict(String owner, String officialUuid, String name) {
            return officialNameConflict(officialUuid, name);
        }

        default YgLoginProfiles.Release releaseOfficial(String owner, String officialUuid) {
            return YgLoginProfiles.Release.NONE;
        }

        default Optional<String> linkedRoleUuid(String owner, String officialUuid) {
            return Optional.empty();
        }

        default boolean canAttach(String owner, String officialUuid, String roleUuid) {
            return false;
        }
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
            public Optional<String> syncOfficial(String owner, String officialUuid, String name) {
                return profiles.syncOfficial(owner, officialUuid, name);
            }

            @Override
            public Optional<String> officialBindConflict(String owner, String officialUuid, String name) {
                return profiles.officialBindConflict(owner, officialUuid, name);
            }

            @Override
            public YgLoginProfiles.Release releaseOfficial(String owner, String officialUuid) {
                return profiles.releaseOfficial(owner, officialUuid);
            }

            @Override
            public Optional<String> linkedRoleUuid(String owner, String officialUuid) {
                return profiles.linkedRoleUuid(owner, officialUuid);
            }

            @Override
            public boolean canAttach(String owner, String officialUuid, String roleUuid) {
                return profiles.canAttach(owner, officialUuid, roleUuid);
            }
        };
    }

    private final LoginStore store;
    private final ProvisionRepository repository;

    /** 没有微软绑定的正版角色按官方 UUID 核对改名；未装配时为空。 */
    private final java.util.function.Function<String, Optional<Map<String, Object>>> linkedRefresher;

    public OfficialProfileLoginSync(LoginStore store, ProvisionRepository repository) {
        this(store, repository, uuid -> Optional.empty());
    }

    public OfficialProfileLoginSync(LoginStore store, ProvisionRepository repository,
                                    java.util.function.Function<String, Optional<Map<String, Object>>> linkedRefresher) {
        this.store = store;
        this.repository = repository;
        this.linkedRefresher = linkedRefresher;
    }

    @Override
    public Optional<Map<String, Object>> refreshLinked(String officialUuid) {
        return linkedRefresher.apply(officialUuid);
    }

    @Override
    public Optional<String> renameConflict(OfficialProfileChange change) {
        if (!store.configured()) return Optional.empty();
        return store.officialBindConflict(change.ownerId(), change.officialUuid(), change.currentName());
    }

    /**
     * 正版解绑：离线档案清除 premiumId；官方角色档案锁定（随机密码、映射名改为 #…）。
     * 失败时抛异常，由 yudream-skin 拒绝解绑（不留下「皮肤角色已删、游戏档案仍是正版」的半成品）。
     */
    @Override
    public void released(String ownerId, String officialUuid) {
        if (!store.configured()) return;
        YgLoginProfiles.Release result = store.releaseOfficial(ownerId, officialUuid);
        System.getLogger("registration-provision").log(System.Logger.Level.INFO,
                "Official profile released owner={0} official={1} result={2}", ownerId, plain(officialUuid), result);
    }

    @Override
    public Optional<String> linkedRoleUuid(String ownerId, String officialUuid) {
        return store.configured() ? store.linkedRoleUuid(ownerId, officialUuid) : Optional.empty();
    }

    @Override
    public boolean canAttach(String ownerId, String officialUuid, String roleUuid) {
        return store.configured() && store.canAttach(ownerId, officialUuid, roleUuid);
    }

    @Override
    public void apply(OfficialProfileChange change) {
        String gameUuid = store.configured()
                ? store.syncOfficial(change.ownerId(), change.officialUuid(), change.currentName()).orElse(change.officialUuid())
                : change.officialUuid();
        repository.find(change.ownerId())
                .filter(record -> plain(String.valueOf(record.get("profileUuid"))).equals(plain(gameUuid)))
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
