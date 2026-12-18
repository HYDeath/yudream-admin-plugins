package online.yudream.base.plugin.bilibilitriple.api;

import java.util.Optional;

/** Server-verified, short-lived admission evidence. No Cookie or token. */
public interface BilibiliTripleApi {
    record Evidence(String userId, String mid, String bvid, long verifiedAt, long expiresAt) { }
    boolean enabled();
    Optional<Evidence> evidence(String userId);
    /** @param avatar 头像的 data URI，还没取到时为空；@param conflict 升级前该 UID 已被多个官网账号用过 */
    record Profile(String mid, String name, String avatar, boolean conflict) { }
    /** 已登记 UID 的公开资料，供后台审核列表显示。 */
    default Optional<Profile> profile(String mid) { return Optional.empty(); }
    /** 把审核申请里已有的核验记录补进永久 UID 登记。 */
    default void importVerified(String userId, String mid, long verifiedAt) { }
}
