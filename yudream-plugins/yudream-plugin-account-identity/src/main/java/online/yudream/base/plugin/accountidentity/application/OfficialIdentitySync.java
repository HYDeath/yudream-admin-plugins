package online.yudream.base.plugin.accountidentity.application;

import online.yudream.base.plugin.skin.api.PluginOfficialProfileSync;

import java.util.Optional;

/**
 * yudream-skin 正版档案 → 身份桥：official-minecraft / mojang / 官方 UUID 关联到站点用户，
 * label 跟随官方改名，externalId（官方 UUID）永不变化。YGLogin 经 /bridge/official/resolve 读取。
 */
public final class OfficialIdentitySync implements PluginOfficialProfileSync {

    private final IdentityService service;

    public OfficialIdentitySync(IdentityService service) {
        this.service = service;
    }

    @Override
    public Optional<String> renameConflict(OfficialProfileChange change) {
        return service.officialConflict(change.ownerId(), change.officialUuid());
    }

    @Override
    public void apply(OfficialProfileChange change) {
        service.upsertOfficial(change.ownerId(), change.officialUuid(), change.currentName(), "yudream-skin");
    }

    @Override
    public void released(String ownerId, String officialUuid) {
        service.releaseOfficial(ownerId, officialUuid);
    }
}
