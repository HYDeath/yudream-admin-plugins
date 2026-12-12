package online.yudream.base.plugin.bilibilitriple.application;

import java.util.List;

/** External protocol port; credentials never leave the server. */
public interface BiliGateway extends AutoCloseable {
    record Qr(String url, String key, String cookie, long expiresAt) { }
    record Session(String mid, String name, String sessdata, String biliJct, String buvid3) { }
    record Login(String status, String message, Session session) { }
    record Video(String bvid, boolean liked, int coins, boolean favoured, boolean completed) { }
    record Comment(String id, String mid, String text, long createdSeconds) { }
    List<Comment> recentComments(String bvid, long fromSeconds);
    Qr generateQr();
    Login pollQr(String key, String cookie);
    List<Video> checkTriples(Session session, List<String> bvids, int coinsRequired);
    @Override default void close() { }
}
