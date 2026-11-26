package online.yudream.plugin.gameassistant.domain;

import java.net.URI;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class GameInputs {
    private static final Pattern APP_PATH = Pattern.compile("^/app/([1-9][0-9]{0,9})(?:/.*)?$");
    private static final Pattern BOX_PATH = Pattern.compile("^/app/topic/game/(?:pc/)?([1-9][0-9]{0,9})/?$");
    private static final Set<String> COUNTRIES = Arrays.stream(Locale.getISOCountries()).collect(Collectors.toUnmodifiableSet());
    private static final Map<String, String> REGIONS = Map.ofEntries(Map.entry("中国", "CN"), Map.entry("国区", "CN"),
            Map.entry("美国", "US"), Map.entry("美区", "US"), Map.entry("香港", "HK"), Map.entry("台湾", "TW"),
            Map.entry("日本", "JP"), Map.entry("韩国", "KR"), Map.entry("英国", "GB"), Map.entry("土耳其", "TR"),
            Map.entry("阿根廷", "AR"), Map.entry("巴西", "BR"), Map.entry("俄罗斯", "RU"));
    private GameInputs() {}

    public static String country(String value) {
        String input = text(value, 40);
        String code = REGIONS.getOrDefault(input, input.isBlank() ? "CN" : input.toUpperCase(Locale.ROOT));
        if (code.equals("UK")) code = "GB";
        if (!COUNTRIES.contains(code)) throw new IllegalArgumentException("地区请使用两字母代码或常见中文国名，例如 CN、US、日本");
        return code;
    }

    public static String appId(String input) {
        String value = text(input, 500);
        if (value.matches("(?i)(?:appid|steam_appid)=[1-9][0-9]{0,9}")) return value.substring(value.indexOf('=') + 1);
        if (value.matches("[1-9][0-9]{0,9}")) return value;
        if (!value.matches("(?i)^https?://.*")) return "";
        try {
            URI uri = URI.create(value);
            if (uri.getRawUserInfo() != null || uri.getPort() != -1) throw new IllegalArgumentException();
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            var pattern = host.equals("store.steampowered.com") ? APP_PATH
                    : Set.of("www.xiaoheihe.cn", "xiaoheihe.cn").contains(host) ? BOX_PATH : null;
            if (pattern != null) {
                var match = pattern.matcher(uri.getPath());
                if (match.matches()) return match.group(1);
            }
        } catch (IllegalArgumentException ignored) { /* Give every unsupported URL the same public error. */ }
        throw new IllegalArgumentException("仅支持 Steam 商店或小黑盒 PC 游戏详情链接，也可以直接输入游戏名或 AppID");
    }

    public static String mode(String input) {
        String mode = text(input, 40).toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        mode = switch (mode) { case "", "price" -> "summary"; case "details", "detailed_info", "basic" -> "info"; default -> mode; };
        if (!Set.of("summary", "history", "regions", "info").contains(mode)) throw new IllegalArgumentException("查询类型须为 summary、history、regions 或 info");
        return mode;
    }

    public static String text(String input, int limit) {
        String value = input == null ? "" : input.strip();
        if (value.length() > limit || value.chars().anyMatch(c -> Character.isISOControl(c))) throw new IllegalArgumentException("输入过长或包含控制字符");
        return value;
    }

    public static String normalizedName(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[\\p{P}\\p{Z}\\s]+", "");
    }

    public static String steamUrl(String appId) { return "https://store.steampowered.com/app/" + numericId(appId) + "/"; }
    public static String heyboxUrl(String appId) { return "https://www.xiaoheihe.cn/app/topic/game/pc/" + numericId(appId); }
    public static String numericId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,9}")) throw new IllegalArgumentException("无效的 Steam AppID");
        return value;
    }
}
