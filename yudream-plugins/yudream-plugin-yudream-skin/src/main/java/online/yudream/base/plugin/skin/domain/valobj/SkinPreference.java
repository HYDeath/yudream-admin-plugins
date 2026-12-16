package online.yudream.base.plugin.skin.domain.valobj;

/**
 * 角色外观偏好（集合 skin_prefs，主键 = 角色 UUID）。
 *
 * <p>premiumUuid：审核时登记 / 管理员关联的正版（Mojang）UUID；正版绑定官方角色（profileKind=official）
 * 自身 UUID 即正版 UUID，无需写入。skinSource：official（跟随正版皮肤，正版角色默认）| library（使用皮肤库所选材质）。
 */
public record SkinPreference(String playerUuid, String ownerId, String premiumUuid, String skinSource, Long updatedAt) {

    public static final String SOURCE_OFFICIAL = "official";
    public static final String SOURCE_LIBRARY = "library";

    public SkinPreference withSource(String source) {
        return new SkinPreference(playerUuid, ownerId, premiumUuid, source, System.currentTimeMillis());
    }

    public SkinPreference withPremiumUuid(String uuid) {
        return new SkinPreference(playerUuid, ownerId, uuid, skinSource, System.currentTimeMillis());
    }
}
