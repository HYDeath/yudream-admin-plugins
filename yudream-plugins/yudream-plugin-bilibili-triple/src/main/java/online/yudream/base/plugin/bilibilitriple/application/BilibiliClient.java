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
        String key = required(qr.data(), "qrcode_key");
        if (!validQr(url, key)) throw failure("B站返回的扫码地址不合法");
        return new Qr(url, key, mergeCookies(cookies, qr.cookies()), clock.millis() + 180_000);
    }

    static boolean validQr(String url, String key) {
        try {
            URI uri = URI.create(url);
            if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || uri.getFragment() != null || uri.getRawQuery() == null || key.isBlank()) return false;
            boolean current = "account.bilibili.com".equals(uri.getHost()) && "/h5/account-h5/auth/scan-web".equals(uri.getRawPath());
            boolean legacy = "passport.bilibili.com".equals(uri.getHost()) && "/h5-app/passport/login/scan".equals(uri.getRawPath());
            if (!current && !legacy) return false;
            Map<String,String> params = new HashMap<>();
            for (String pair : uri.getRawQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length != 2 || params.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(parts[1], StandardCharsets.UTF_8)) != null) return false;
            }
            return key.equals(params.get("qrcode_key")) && "close".equals(params.getOrDefault("callback", "close"));
        } catch (IllegalArgumentException e) { return false; }
    }

    private String publicMixin;
    private volatile long mixinExpiresAt;

    private synchronized String commentMixin() {
        if (publicMixin == null || clock.millis() >= mixinExpiresAt) {
            JsonNode keys = get(API + "/x/web-interface/nav", Map.of(), "").data().path("wbi_img");
            publicMixin = CommentQuery.mixin(required(keys, "img_url"), required(keys, "sub_url"));
            mixinExpiresAt = clock.millis() + Duration.ofHours(12).toMillis();
        }
        return publicMixin;
    }

    static void collectComment(JsonNode reply, long fromSeconds, List<Comment> comments) {
        long created = reply.path("ctime").asLong();
        if (created >= fromSeconds) {
            comments.add(new Comment(reply.path("rpid_str").asText(reply.path("rpid").asText()),
                    reply.path("mid").asText(reply.path("member").path("mid").asText()),
                    reply.path("content").path("message").asText(), created,
                    reply.path("member").path("uname").asText(""), reply.path("member").path("avatar").asText("")));
        }
    }

    @Override public List<Comment> recentComments(String bvid, long fromSeconds) {
        String aid = CommentQuery.aid(bvid);
        String mixin = commentMixin();
        List<Comment> comments = new ArrayList<>();
        String offset = "";
        for (int page = 0; page < 4; page++) {
            String cursor = mapper.createObjectNode().put("offset", offset).toString();
            var query = CommentQuery.signed(aid, cursor, mixin, clock.instant().getEpochSecond());
            JsonNode data = get(API + "/x/v2/reply/wbi/main", query, "").data();
            boolean older = false;
            for (JsonNode reply : data.path("replies")) {
                if (reply.path("ctime").asLong() < fromSeconds) older = true;
                collectComment(reply, fromSeconds, comments);
                for (JsonNode nested : reply.path("replies")) collectComment(nested, fromSeconds, comments);
            }
            offset = data.path("cursor").path("pagination_reply").path("next_offset").asText("");
            if (older || offset.isEmpty() || data.path("cursor").path("is_end").asBoolean()) break;
        }
        return comments;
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
        String buvid = cookieOrQuery(all, loginUrl, "buvid3");
        if (sess.isBlank()) throw failure("B站未返回有效会话，请重新扫码");
        Session temporary = new Session("", "", sess, buvid);
        // Always verify the identity with nav; a browser-supplied UID is never accepted.
        JsonNode nav = get(API + "/x/web-interface/nav", Map.of(), sessionCookie(temporary)).data();
        if (!nav.path("isLogin").asBoolean(false)) throw BiliFailure.expired();
        String mid = required(nav, "mid");
        if (!mid.matches("[1-9][0-9]{0,19}")) throw failure("B站返回的用户身份无效");
        return new Login("success", "扫码已确认，请核对账号", new Session(mid, nav.path("uname").asText(""), sess, buvid), nav.path("face").asText(""));
    }
    @Override public Face face(Session session) {
        try {
            JsonNode nav = get(API + "/x/web-interface/nav", Map.of(), sessionCookie(session), false).data();
            return session.mid().equals(nav.path("mid").asText("")) ? new Face(nav.path("uname").asText(""), nav.path("face").asText("")) : new Face("", "");
        } catch (RuntimeException e) { return new Face("", ""); }
    }
    @Override public List<Video> checkTriples(Session session, List<String> bvids, int coinsRequired) {
        List<Video> results = new ArrayList<>();
        BiliFailure rejected = null;
        for (String bvid : bvids) {
            if (!SettingsService.validBvid(bvid)) throw new IllegalArgumentException("BVID 格式不正确");
            String cookie = sessionCookie(session);
            // 视频编号在本地换算：视频信息接口常被风控，不能让它影响三连核验
            String aid = CommentQuery.aid(bvid);
            JsonNode like, coin, fav;
            try {
                like = get(API + "/x/web-interface/archive/has/like", Map.of("bvid", bvid), cookie).data();
                coin = get(API + "/x/web-interface/archive/coins", Map.of("bvid", bvid), cookie).data();
                fav = get(API + "/x/v2/fav/video/favoured", Map.of("aid", aid), cookie).data();
            } catch (RuntimeException e) {
                // 只有这个视频查不了（例如已被删除）：跳过它，别的视频照常查
                if (e instanceof BiliFailure failure && failure.kind().equals(BiliFailure.REJECTED)) { rejected = failure; continue; }
                // 每个视频单独发奖，所以全部都查；已有完成的视频时，后面的查询失败不能连累它
                if (results.stream().anyMatch(Video::completed)) break;
                throw e;
            }
            boolean liked = like.asInt(0) == 1;
            int coins = coin.path("multiply").asInt(0);
            boolean favoured = fav.path("favoured").asBoolean(false);
            Video video = new Video(bvid, liked, coins, favoured, liked && coins >= coinsRequired && favoured);
            results.add(video);
        }
        if (results.isEmpty() && rejected != null) throw rejected;
        return List.copyOf(results);
    }
    @Override public boolean completed(Session session, String bvid, int coinsRequired) {
        if (!SettingsService.validBvid(bvid)) throw new IllegalArgumentException("BVID 格式不正确");
        String cookie = sessionCookie(session);
        // 投币最少人做，先查它
        return get(API + "/x/web-interface/archive/coins", Map.of("bvid", bvid), cookie).data().path("multiply").asInt(0) >= coinsRequired
                && get(API + "/x/web-interface/archive/has/like", Map.of("bvid", bvid), cookie).data().asInt(0) == 1
                && get(API + "/x/v2/fav/video/favoured", Map.of("aid", CommentQuery.aid(bvid)), cookie).data().path("favoured").asBoolean(false);
    }
    @Override public Info info(String bvid) {
        if (!SettingsService.validBvid(bvid)) throw new IllegalArgumentException("BVID 格式不正确");
        JsonNode data = get(API + "/x/web-interface/view", Map.of("bvid", bvid), "", false).data();
        return new Info(required(data, "title"), data.path("owner").path("name").asText(""), data.path("pic").asText(""));
    }
    @Override public Image image(String url) {
        try {
            var response = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "Mozilla/5.0 YuDreamCommunity/1.0").header("Referer", "https://www.bilibili.com/").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                byte[] bytes = stream.readNBytes(300_001);
                if (response.statusCode() != 200 || bytes.length > 300_000) throw failure("图片不可用");
                return new Image(response.headers().firstValue("content-type").orElse("").split(";", 2)[0].trim().toLowerCase(Locale.ROOT), bytes);
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw failure("请求已取消"); }
        catch (java.io.IOException e) { throw failure("图片不可用"); }
    }
    private Reply get(String endpoint, Map<String, String> params, String cookies) { return get(endpoint, params, cookies, true); }
    /** essential=false：只影响展示的请求，被拦时直接放弃，不让扫码与评论核验一起进入冷却。 */
    private Reply get(String endpoint, Map<String, String> params, String cookies, boolean essential) {
        return guard.execute(() -> {
            String query = params.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).reduce((a,b) -> a + "&" + b).orElse("");
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(endpoint + (query.isEmpty() ? "" : "?" + query)))
                    .timeout(Duration.ofSeconds(8)).header("User-Agent", "Mozilla/5.0 YuDreamCommunity/1.0")
                    .header("Origin", "https://www.bilibili.com").header("Referer", "https://www.bilibili.com/")
                    .header("Accept", "application/json");
            try {
                // 放在 try 里：Cookie 含非法字符时，JDK 的报错会带上整段内容，不能往外传
                if (!cookies.isBlank()) request.header("Cookie", cookies);
                HttpResponse<java.io.InputStream> response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                try (var stream = response.body()) {
                    if (essential && (response.statusCode() == 412 || response.statusCode() == 429)) guard.risk();
                    if (response.statusCode() / 100 != 2) throw unreachable("B站服务暂不可用");
                    byte[] bytes = stream.readNBytes(1_048_577);
                    if (bytes.length > 1_048_576) throw failure("B站响应超过允许大小");
                    JsonNode root = mapper.readTree(bytes);
                    if (root == null || !root.has("code")) throw failure("B站响应格式不正确");
                    int code = root.path("code").asInt(-1);
                    // Guest navigation returns -101 together with the public WBI keys.
                    if (code == -101 && endpoint.equals(API + "/x/web-interface/nav") && cookies.isEmpty()
                            && root.path("data").has("wbi_img")) return new Reply(root.path("data"), "");
                    if (code == -101 || code == -111) throw BiliFailure.expired();
                    if (essential && (code == -412 || code == -799 || code == -352)) guard.risk();
                    if (code == -403 && endpoint.endsWith("/reply/wbi/main")) mixinExpiresAt = 0;
                    if (code != 0) throw new BiliFailure(BiliFailure.REJECTED, 502, "B站未能完成查询（代码 " + code + "）", 0);
                    String issued = response.headers().allValues("set-cookie").stream().map(v -> v.split(";",2)[0]).reduce((a,b) -> a + "; " + b).orElse("");
                    return new Reply(root.path("data"), issued);
                }
            } catch (BiliFailure e) { throw e; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw failure("请求已取消"); }
            catch (Exception e) { throw unreachable("B站连接失败，请稍后重试"); }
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
    private static String sessionCookie(Session session) { return mergeCookies("SESSDATA=" + session.sessdata(), "buvid3=" + session.buvid3()); }
    private static String required(JsonNode node, String key) { String value = node.path(key).asText(""); if (value.isBlank()) throw failure("B站响应缺少必要字段"); return value; }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("%7E", "~"); }
    private static BiliFailure unreachable(String message) { return new BiliFailure(BiliFailure.UNREACHABLE, 502, message, 0); }
    private static BiliFailure failure(String message) { return new BiliFailure("upstream", 502, message, 0); }
    @Override public void close() { guard.close(); client.shutdownNow(); }
}
