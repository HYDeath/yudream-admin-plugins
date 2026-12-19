package online.yudream.base.plugin.bilibilitriple.application;

import java.util.List;

/** External protocol port; credentials never leave the server. */
public interface BiliGateway extends AutoCloseable {
    record Qr(String url, String key, String cookie, long expiresAt) { }
    record Session(String mid, String name, String sessdata, String biliJct, String buvid3) { }
    record Login(String status, String message, Session session, String face) {
        public Login(String status, String message, Session session) { this(status, message, session, ""); }
    }
    record Video(String bvid, boolean liked, int coins, boolean favoured, boolean completed) { }
    record Comment(String id, String mid, String text, long createdSeconds, String name, String face) {
        public Comment(String id, String mid, String text, long createdSeconds) { this(id, mid, text, createdSeconds, "", ""); }
    }
    record Info(String title, String owner, String cover) { }
    record Image(String type, byte[] bytes) { }
    /** 视频公开信息，不带登录会话。 */
    default Info info(String bvid) { throw new UnsupportedOperationException(); }
    /** 下载图片；地址由 {@link MediaCache} 限定在 B 站图片域名。 */
    default Image image(String url) { throw new UnsupportedOperationException(); }
    List<Comment> recentComments(String bvid, long fromSeconds);
    Qr generateQr();
    Login pollQr(String key, String cookie);
    /** 用本人会话读取昵称与头像；只影响展示，失败时返回空值。 */
    default Face face(Session session) { return new Face("", ""); }
    record Face(String name, String face) { }
    List<Video> checkTriples(Session session, List<String> bvids, int coinsRequired);
    @Override default void close() { }
}
