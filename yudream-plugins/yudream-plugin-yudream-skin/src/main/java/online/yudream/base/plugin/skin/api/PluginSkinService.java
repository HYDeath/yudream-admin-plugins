package online.yudream.base.plugin.skin.api;

import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stable service contract exposed by the yudream-skin plugin. */
public interface PluginSkinService {
    List<PluginSkinProfile> findProfilesByOwner(String ownerId);
    Optional<PluginSkinProfile> findProfileByName(String name);
    Optional<PluginSkinProfile> findProfileByUuid(String uuid);
    List<PluginSkinProfile> findProfilesByNames(List<String> names);
    /** 指定用户的全部衣柜条目（只读视图，按收藏时间升序之外的顺序不作保证）。 */
    List<PluginSkinClosetItem> findClosetByOwner(String ownerId);
    /**
     * 上传皮肤 PNG（base64）到指定用户的皮肤库并加入衣柜，返回新衣柜条目。
     * 校验失败（非 PNG、base64 非法等）抛出 {@link IllegalArgumentException}。
     */
    PluginSkinClosetItem uploadClosetSkin(String ownerId, String name, String model, String base64);
    /**
     * 上传披风 PNG（base64）到指定用户的皮肤库并加入衣柜，返回新衣柜条目。
     * 校验失败（非 PNG、base64 非法等）抛出 {@link IllegalArgumentException}。
     */
    PluginSkinClosetItem uploadClosetCape(String ownerId, String name, String base64);
    /**
     * 为指定用户创建 Minecraft 角色。角色名重复或超出上限时抛出
     * {@link IllegalArgumentException}。首个角色自动成为默认角色。
     */
    PluginSkinProfile createPlayerForOwner(String ownerId, String name);
    /**
     * 1.8.4：该角色在游戏里别人实际看到的皮肤（皮肤库 → 正版 → 同名正版 → 默认），材质文件用 {@link #readTexture} 读。
     * 可能访问 Mojang；角色不存在或暂时取不到时为空。
     */
    default Optional<PluginSkinTexture> findGameSkin(String playerName) {
        return Optional.empty();
    }

    Optional<PluginSkinTexture> findTextureByHash(String hash);
    Optional<PluginStoredFile> readTexture(String hash);
    void setProfileTexture(String uuid, String textureType, String textureHash);
    void clearProfileTexture(String uuid, String textureType);
    /**
     * 删除指定用户自己的一个衣柜条目。条目不存在或不属于该用户时抛出
     * {@link IllegalArgumentException}（YAP §6.11 删除端点的落点）。
     */
    void removeClosetSkin(String ownerId, String itemId);
    /**
     * 给指定用户自己的一个衣柜条目改显示名（与官网衣柜同一存储）。名称去首尾空白后 1–32 字；
     * 名称不合法、条目不存在或不属于该用户时抛出 {@link IllegalArgumentException}。
     */
    default PluginSkinClosetItem renameClosetItem(String ownerId, String itemId, String name) {
        throw new UnsupportedOperationException("renameClosetItem");
    }
    /**
     * 公共皮肤库（站点公开纹理 + 用户自己上传的私有纹理），page 从 1 起。
     * YAP §6.11 library 端点的数据源。
     */
    List<PluginSkinTexture> findVisibleTextures(String ownerId, int page, int size);
    /**
     * 把公共纹理或自己上传的纹理收进衣柜（幂等：同纹理同用户为同一条目）。
     * 纹理不存在，或非公开且非自己上传时抛出 {@link IllegalArgumentException}。
     */
    PluginSkinClosetItem collectTextureToCloset(String ownerId, String textureHash, String itemName);
    /**
     * 启动器推送式正版绑定/会话续推：站点用 Minecraft access_token 直连官方 profile
     * 完成所有权验证（404 = 无 Java profile），首次建立绑定（冲突裁决同网页流程），
     * 已有生效绑定且官方 UUID 一致时视为会话续推（刷新直通会话与角色名快照）。
     * 返回 {bind, profile} 视图；验证失败、冲突或功能未开放抛 {@link IllegalArgumentException}。
     */
    Map<String, Object> bindOfficialFromLauncher(String ownerId, String accessToken, Long expiresAt);

    /**
     * 该角色是否为生效中正版绑定的官方角色（UUID = 官方 UUID）。
     * registration-provision 开通游戏登录时据此写入 YGLogin premiumId。
     */
    default boolean isOfficialProfile(String profileUuid) {
        return false;
    }

    /**
     * 以官方公开档案（按 UUID 查询，无需玩家令牌）重新核对正版角色名并同步改名；
     * 官方 UUID 永不变化。返回 {officialUuid, name, renamed, conflict}；未绑定时抛
     * {@link IllegalArgumentException}，官方服务不可用时抛 {@link IllegalStateException}。
     */
    default Map<String, Object> refreshOfficialProfile(String officialUuid) {
        throw new UnsupportedOperationException("当前 yudream-skin 版本不支持正版档案刷新");
    }

    /**
     * 1.8.3：正版改名后让皮肤站角色名跟上。names 为角色 UUID → 官方当前名（调用方须已按官方 UUID 核对过）。
     * 新名已是别的角色时不抢名，该角色保持原名并出现在返回值里；同一批里互相让名（两人互换）可以一次改完。
     * 找不到的角色忽略。
     */
    default java.util.Set<String> followOfficialNames(Map<String, String> names) {
        throw new UnsupportedOperationException("当前 yudream-skin 版本不支持正版改名同步");
    }

    /**
     * 登记 / 解除角色的正版（Mojang）UUID：审核时登记了正版账号的玩家由 registration 流程调用，
     * 管理员也可在后台关联。登记后该角色默认使用正版皮肤（sessionserver 按需同步），
     * 玩家在皮肤库选用材质即覆盖，可随时切回正版皮肤。premiumUuid 为空 = 解除。
     * 同一正版 UUID 只能关联一个角色，冲突时抛 {@link IllegalArgumentException}。
     */
    default void linkPremiumUuid(String profileUuid, String premiumUuid) {
        throw new UnsupportedOperationException("当前 yudream-skin 版本不支持登记正版 UUID");
    }

    /** 角色的正版 UUID（正版绑定官方角色 = 自身 UUID；否则为登记值）；没有则为空。 */
    default Optional<String> premiumUuid(String profileUuid) {
        return Optional.empty();
    }

    /** 1.8.1：该正版 UUID 当前通过微软验证绑定在哪个官网账号；没有生效中的绑定则为空。 */
    default Optional<String> officialBindOwner(String officialUuid) {
        return Optional.empty();
    }

    // ---- 1.8.0：公开上传 / 我的上传 / 皮肤库搜索 ----

    /** 站点是否允许玩家公开上传。 */
    default boolean publicUploadEnabled() {
        return false;
    }

    /** 同 {@link #uploadClosetSkin(String, String, String, String)}，并指定是否公开；站点不允许公开时存为私有。 */
    default PluginSkinClosetItem uploadClosetSkin(String ownerId, String name, String model, String base64, boolean publicAccess) {
        throw new UnsupportedOperationException("uploadClosetSkin(public)");
    }

    /** 同 {@link #uploadClosetCape(String, String, String)}，并指定是否公开；站点不允许公开时存为私有。 */
    default PluginSkinClosetItem uploadClosetCape(String ownerId, String name, String base64, boolean publicAccess) {
        throw new UnsupportedOperationException("uploadClosetCape(public)");
    }

    /**
     * 某位玩家眼中的材质：自己上传的用自己的名称、类型、手臂和公开设置；收藏来的沿用收藏时的类型和手臂，
     * publicAccess 表示它现在是否仍在公共皮肤库。
     */
    default Optional<PluginSkinTexture> findTextureFor(String ownerId, String hash) {
        return findTextureByHash(hash);
    }

    /**
     * 公共皮肤库（只含公开上传）：q 匹配名称 / 上传者角色名，type = skin | cape | all，sort = new | hot，size ≤ 48。
     * 返回 {records:[{hash,name,type,model,uploadedAt,uploader,uses,mine}],total,page,size}。
     */
    default Map<String, Object> gallery(String viewerId, String q, String type, String sort, int page, int size) {
        throw new UnsupportedOperationException("gallery");
    }

    /** 自己上传的材质，最新在前：[{hash,name,type,model,publicAccess,uploadedAt,size,uses}]。 */
    default List<Map<String, Object>> myUploads(String ownerId) {
        throw new UnsupportedOperationException("myUploads");
    }

    /** 修改自己上传的材质，返回 myUploads 的一行；不是自己的上传抛 {@link IllegalArgumentException}。 */
    default Map<String, Object> updateMyUpload(String ownerId, String hash, String name, boolean publicAccess) {
        throw new UnsupportedOperationException("updateMyUpload");
    }

    /** 删除自己上传的材质，返回 {deleted, unpublished}；不是自己的上传抛 {@link IllegalArgumentException}。 */
    default Map<String, Object> deleteMyUpload(String ownerId, String hash) {
        throw new UnsupportedOperationException("deleteMyUpload");
    }
}
