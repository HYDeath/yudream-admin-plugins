package online.yudream.base.plugin.registrationprovision.application;

import online.yudream.base.plugin.registrationprovision.infrastructure.YgLoginProfiles;
import online.yudream.base.plugin.skin.api.PluginSkinGameLogin;
import online.yudream.base.plugin.skin.api.PluginSkinProfile;

/** 官网角色页的“皮肤库登录”开关 → YGLogin user_profiles.skinId（默认关闭）。 */
public final class SkinGameLogin implements PluginSkinGameLogin {

    /** 共享登录库访问（生产实现为 {@link YgLoginProfiles}；测试替换为内存实现）。 */
    public interface Store {
        boolean configured();

        YgLoginProfiles.SkinLogin state(String owner, String skinUuid, String name);

        YgLoginProfiles.SkinLogin update(String owner, String skinUuid, String name, boolean enabled);
    }

    public static Store of(YgLoginProfiles profiles) {
        return new Store() {
            @Override
            public boolean configured() {
                return profiles.configured();
            }

            @Override
            public YgLoginProfiles.SkinLogin state(String owner, String skinUuid, String name) {
                return profiles.skinLogin(owner, skinUuid, name);
            }

            @Override
            public YgLoginProfiles.SkinLogin update(String owner, String skinUuid, String name, boolean enabled) {
                return profiles.setSkinLogin(owner, skinUuid, name, enabled);
            }
        };
    }

    private final Store store;

    public SkinGameLogin(Store store) {
        this.store = store;
    }

    @Override
    public State state(PluginSkinProfile profile) {
        if (!store.configured()) return new State(false, false, false, "游戏登录服务未接入");
        return view(store.state(profile.ownerId(), profile.uuid(), profile.name()));
    }

    @Override
    public State update(PluginSkinProfile profile, boolean enabled) {
        if (!store.configured()) throw new IllegalStateException("游戏登录服务未接入");
        return view(store.update(profile.ownerId(), profile.uuid(), profile.name(), enabled));
    }

    private static State view(YgLoginProfiles.SkinLogin login) {
        return new State(login.available(), login.enabled(), login.premium(), login.reason());
    }
}
