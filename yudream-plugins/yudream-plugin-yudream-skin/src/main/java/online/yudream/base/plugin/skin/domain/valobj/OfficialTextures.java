package online.yudream.base.plugin.skin.domain.valobj;

/**
 * 正版材质缓存（集合 official_textures，主键 = 正版 UUID）。
 *
 * <p>skinUrl / capeUrl 是 Mojang textures.minecraft.net 的内容寻址地址：地址不变即材质未变（等价 ETag），
 * 不再重复下载；变化时下载 PNG 以 SHA-256 存入本站材质库（skinHash / capeHash），对外始终指向本站材质端点。
 * checkedAt = 最近一次向 sessionserver 核对的时间；changedAt = 最近一次材质实际变化的时间；
 * error = 最近一次核对失败原因（unavailable / not_found / import_failed），成功时为空。
 */
public record OfficialTextures(
        String premiumUuid,
        String name,
        String skinHash,
        String skinModel,
        String skinUrl,
        String capeHash,
        String capeUrl,
        Long checkedAt,
        Long changedAt,
        String error
) {
}
