package online.yudream.base.plugin.bilibilitriple.application;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** The original site's WBI query format for the public, chronological comment list. */
final class CommentQuery {
    private static final int[] ORDER = {46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,
            27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13};

    private static final String ALPHABET = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf";
    private static final int[] DIGITS = {6, 4, 2, 3, 1, 5, 0, 7, 8};

    static String aid(String bvid) {
        if (!SettingsService.validBvid(bvid)) throw new IllegalArgumentException("视频编号无效");
        long decoded = 0;
        for (int position : DIGITS) {
            int digit = ALPHABET.indexOf(bvid.charAt(3 + position));
            if (digit < 0) throw new IllegalArgumentException("视频编号无效");
            decoded = decoded * 58 + digit;
        }
        long aid = (decoded & 2251799813685247L) ^ 23442827791579L;
        if (aid == 0) throw new IllegalArgumentException("视频编号无效");
        return Long.toString(aid);
    }

    private static String key(String url) {
        String path = URI.create(url).getPath();
        String name = path.substring(path.lastIndexOf('/') + 1).split("[.]", 2)[0];
        if (!name.matches("[a-zA-Z0-9]{32}")) throw new IllegalStateException("暂时无法获取评论信息");
        return name;
    }

    static String mixin(String imageUrl, String subUrl) {
        String keys = key(imageUrl) + key(subUrl);
        StringBuilder mixin = new StringBuilder();
        for (int i : ORDER) mixin.append(keys.charAt(i));
        return mixin.toString();
    }

    static Map<String,String> signed(String aid, String cursor, String mixin, long seconds) {
        var params = new TreeMap<>(Map.of("oid", aid, "type", "1", "mode", "2", "plat", "1",
                "web_location", "1315875", "pagination_str", cursor.replaceAll("[!'()*]", ""), "wts", Long.toString(seconds)));
        String query = params.entrySet().stream().map(entry -> entry.getKey() + "=" +
                URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8).replace("+", "%20").replace("%7E", "~"))
                .collect(Collectors.joining("&"));
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest((query + mixin).getBytes(StandardCharsets.UTF_8));
            params.put("w_rid", HexFormat.of().formatHex(digest));
            return params;
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
