package online.yudream.base.plugin.bilibilitriple.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.risk.BiliFailure;
import online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard;

/** Read-only Bilibili queries. Does not like, coin or favourite on a user's behalf. */
public final class BilibiliClient implements BiliGateway {
    private static final String API = "https://api.bilibili.com";
    private static final String PASSPORT = "https://passport.bilibili.com";
    private final ObjectMapper mapper;
    private final UpstreamGuard guard;
    private final HttpClient client;
    private final Clock clock;
    record Reply(JsonNode data, String cookies) { }

    public BilibiliClient(ObjectMapper mapper, UpstreamGuard guard, Clock clock) {
        this.mapper = mapper; this.guard = guard; this.clock = clock;
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    @Override public Qr generateQr() {
        Reply finger = get(API + "/x/frontend/finger/spi", Map.of(), "");
        String cookies = mergeCookies(finger.cookies(), "buvid3=" + finger.data().path("b_3").asText(""), "buvid4=" + finger.data().path("b_4").asText(""));
        Reply qr = get(PASSPORT + "/x/passport-login/web/qrcode/generate", Map.of(), cookies);
        String url = required(qr.data(), "url");
        URI parsed = URI.create(url);
        // B站扫码登录地址已从 passport.bilibili.com/h5-app/... 迁到 account.bilibili.com/h5/account-h5/auth/scan-web
        if (!"https".equals(parsed.getScheme()) || !java.util.Set.of("passport.bilibili.com", "account.bilibili.com").contains(parsed.getHost()))
            throw failure("B站返回的扫码地址不合法");
        return new Qr(url, required(qr.data(), "qrcode_key"), mergeCookies(cookies, qr.cookies()), clock.millis() + 180_000);
    }
    @Override public Login pollQr(String key, String cookie) {
        Reply reply = get(PASSPORT + "/x/passport-login/web/qrcode/poll", Map.of("qrcode_key", key), cookie);
        int code = reply.data().path("code").asInt(-1);
        if (code == 86101) return new Login("waiting", "等待扫码", null);
        if (code == 86090) return new Login("scanned", "已扫码，请在手机上确认", null);
        if (code == 86038) return new Login("expired", "二维码已过期", null);
        if (code != 0) throw failure("扫码未完成，请重新生成二维码");
        String loginUrl = reply.data().path("url").asText("");
        String all = mergeCookies(reply.cookies(), cookie);
        String sess = cookieOrQuery(all, loginUrl, "SESSDATA");
        String jct = cookieOrQuery(all, loginUrl, "bili_jct");
        String buvid = cookieOrQuery(all, loginUrl, "buvid3");
        if (sess.isBlank() || jct.isBlank()) throw failure("B站未返回有效会话，请重新扫码");
        Session temporary = new Session("", "", sess, jct, buvid);
        // Always verify the identity with nav; a browser-supplied UID is never accepted.
        JsonNode nav = get(API + "/x/web-interface/nav", Map.of(), sessionCookie(temporary)).data();
        if (!nav.path("isLogin").asBoolean(false)) throw BiliFailure.expired();
        String mid = required(nav, "mid");
        if (!mid.matches("[1-9][0-9]{0,19}")) throw failure("B站返回的用户身份无效");
        return new Login("success", "扫码已确认，请核对账号", new Session(mid, nav.path("uname").asText(""), sess, jct, buvid));
    }
    @Override public List<Video> checkTriples(Session session, List<String> bvids, int coinsRequired) {
        List<Video> results = new ArrayList<>();
        for (String bvid : bvids) {
            if (!SettingsService.validBvid(bvid)) throw new IllegalArgumentException("BVID 格式不正确");
            String cookie = sessionCookie(session);
            JsonNode info = get(API + "/x/web-interface/view", Map.of("bvid", bvid), cookie).data();
            String aid = required(info, "aid");
            if (!aid.matches("[1-9][0-9]*")) throw failure("无法读取视频编号");
            JsonNode like = get(API + "/x/web-interface/archive/has/like", Map.of("bvid", bvid), cookie).data();
            JsonNode coin = get(API + "/x/web-interface/archive/coins", Map.of("bvid", bvid), cookie).data();
            JsonNode fav = get(API + "/x/v2/fav/video/favoured", Map.of("aid", aid), cookie).data();
            boolean liked = like.asInt(0) == 1;
            int coins = coin.path("multiply").asInt(0);
            boolean favoured = fav.path("favoured").asBoolean(false);
            Video video = new Video(bvid, liked, coins, favoured, liked && coins >= coinsRequired && favoured);
            results.add(video);
            if (video.completed()) break;
        }
        return List.copyOf(results);
    }
    private Reply get(String endpoint, Map<String, String> params, String cookies) {
        return guard.execute(() -> {
            String query = params.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).reduce((a,b) -> a + "&" + b).orElse("");
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(endpoint + (query.isEmpty() ? "" : "?" + query)))
                    .timeout(Duration.ofSeconds(8)).header("User-Agent", "Mozilla/5.0 YuDreamCommunity/1.0")
                    .header("Origin", "https://www.bilibili.com").header("Referer", "https://www.bilibili.com/")
                    .header("Accept", "application/json");
            if (!cookies.isBlank()) request.header("Cookie", cookies);
            try {
                HttpResponse<java.io.InputStream> response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                try (var stream = response.body()) {
                    if (response.statusCode() == 412 || response.statusCode() == 429) guard.risk();
                    if (response.statusCode() / 100 != 2) throw failure("B站服务暂不可用");
                    byte[] bytes = stream.readNBytes(1_048_577);
                    if (bytes.length > 1_048_576) throw failure("B站响应超过允许大小");
                    JsonNode root = mapper.readTree(bytes);
                    if (root == null || !root.has("code")) throw failure("B站响应格式不正确");
                    int code = root.path("code").asInt(-1);
                    if (code == -101 || code == -111) throw BiliFailure.expired();
                    if (code == -412 || code == -799 || code == -352) guard.risk();
                    if (code != 0) throw failure("B站未能完成查询（代码 " + code + "）");
                    String issued = response.headers().allValues("set-cookie").stream().map(v -> v.split(";",2)[0]).reduce((a,b) -> a + "; " + b).orElse("");
                    return new Reply(root.path("data"), issued);
                }
            } catch (BiliFailure e) { throw e; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw failure("请求已取消"); }
            catch (Exception e) { throw failure("B站连接失败，请稍后重试"); }
        });
    }
    static String mergeCookies(String... groups) {
        Map<String,String> values = new LinkedHashMap<>();
        for (String group : groups) for (String part : group.split(";")) {
            String[] pair = part.trim().split("=",2);
            if (pair.length == 2 && !pair[1].isBlank()) values.putIfAbsent(pair[0], pair[1]);
        }
        return values.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).reduce((a,b) -> a + "; " + b).orElse("");
    }
    static String cookieOrQuery(String cookies, String url, String key) {
        for (String part : cookies.split(";")) { String[] pair = part.trim().split("=",2); if (pair.length == 2 && pair[0].equals(key)) return pair[1]; }
        try {
            String query = URI.create(url).getRawQuery();
            if (query != null) for (String part : query.split("&")) { String[] pair = part.split("=",2); if (pair.length == 2 && pair[0].equals(key)) return URLDecoder.decode(pair[1], StandardCharsets.UTF_8); }
        } catch (IllegalArgumentException ignored) { }
        return "";
    }
    private static String sessionCookie(Session session) { return mergeCookies("SESSDATA=" + session.sessdata(), "bili_jct=" + session.biliJct(), "buvid3=" + session.buvid3()); }
    private static String required(JsonNode node, String key) { String value = node.path(key).asText(""); if (value.isBlank()) throw failure("B站响应缺少必要字段"); return value; }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static BiliFailure failure(String message) { return new BiliFailure("upstream", 502, message, 0); }
    @Override public void close() { guard.close(); client.shutdownNow(); }
}
