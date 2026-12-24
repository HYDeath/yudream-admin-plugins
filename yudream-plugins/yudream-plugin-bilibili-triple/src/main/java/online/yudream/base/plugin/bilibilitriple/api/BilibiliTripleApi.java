package online.yudream.base.plugin.bilibilitriple.api;

import java.util.List;
import java.util.Map;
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

    /** 扫码核验确认完成的三连，永久保留；同一官网账号、UID、视频只有一条。评论口令看不到三连状态，不算。 */
    record Completion(String userId, String mid, String bvid, long verifiedAt) { }
    /** 该账号全部完成记录；UID 已被管理员释放的不再返回。 */
    default List<Completion> completions(String userId) { return List.of(); }
    /** 本次启动以来、指定时间之后新完成的记录，供游戏服尽快发奖；漏掉的由进服时的完整查询补上。 */
    default List<Completion> recentCompletions(long since) { return List.of(); }
    record PromoVideo(String bvid, String title) { }
    /** 当前指定的宣传视频。 */
    default List<PromoVideo> promoVideos() { return List.of(); }
    /** 该账号最近核验过的 B 站账号。 */
    default Optional<Profile> account(String userId) { return Optional.empty(); }
    /** 临时扫码授权还有效，或保存着可用的登录，可以直接核验。 */
    default boolean scanActive(String userId) { return false; }
    /** 玩家同意后加密保存的 B 站登录；这里只有公开信息。usable 为 false 表示凭证已删除，要重新扫码。 */
    record SavedLogin(String mid, String name, boolean usable) { }
    default Optional<SavedLogin> savedLogin(String userId) { return Optional.empty(); }
    /**
     * 玩家进服时调用，bvids 是还没领过的视频。返回：queued 已排队；空串 不用查；none 没保存过登录；
     * rescan 登录失效要重新扫码；unavailable 官网密钥有问题。查到完成后出现在 {@link #recentCompletions}。
     */
    default String autoCheck(String userId, List<String> bvids) { return ""; }
    /** 指定时间之后发现登录失效的账号和发现时间。 */
    default Map<String,Long> recentlyExpired(long since) { return Map.of(); }
    /** 解绑：删除保存的登录。 */
    default void forgetLogin(String userId) { }

    /** 游戏内发起扫码、查询扫码和核验；与官网页面走同一套限流和归属检查。扫码后会加密保存登录，调用方须先告知玩家。 */
    default Map<String,Object> startScan(String userId) { throw new IllegalStateException("当前版本不支持游戏内扫码"); }
    default Map<String,Object> pollScan(String userId, String ticket) { throw new IllegalStateException("当前版本不支持游戏内扫码"); }
    default Map<String,Object> verify(String userId) { throw new IllegalStateException("当前版本不支持游戏内核验"); }
}
