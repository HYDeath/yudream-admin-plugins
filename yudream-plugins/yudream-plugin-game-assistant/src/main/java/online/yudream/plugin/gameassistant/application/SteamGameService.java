package online.yudream.plugin.gameassistant.application;

import com.fasterxml.jackson.databind.JsonNode;
import online.yudream.plugin.gameassistant.domain.GameInputs;
import online.yudream.plugin.gameassistant.domain.PriceHistory;
import online.yudream.plugin.gameassistant.infrastructure.GameJsonClient;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.*;

public final class SteamGameService {
    private final GameJsonClient client;
    private final Clock clock;
    private final GameCache cache;
    public SteamGameService(GameJsonClient client, Clock clock) { this.client = client; this.clock = clock; cache = new GameCache(clock); }

    public GameResult query(String input, String requestedMode, String requestedCountry) {
        String game = GameInputs.text(input, 500), mode = GameInputs.mode(requestedMode), country = GameInputs.country(requestedCountry);
        if (game.isEmpty()) throw new IllegalArgumentException("请输入游戏名称、Steam AppID 或游戏详情链接");
        return cache.get(game + ":" + mode + ":" + country, Duration.ofMinutes(2), () -> load(game, mode, country));
    }

    private GameResult load(String game, String mode, String country) {
        String appId = GameInputs.appId(game);
        if (appId.isEmpty()) {
            JsonNode search = client.get(uri("https://store.steampowered.com/api/storesearch/", "term", game, "cc", country, "l", "schinese"));
            List<Map<String, String>> matches = new ArrayList<>();
            for (JsonNode item : search.path("items")) {
                String id = item.path("id").asText(""), name = item.path("name").asText("");
                if (id.matches("[1-9][0-9]{0,9}") && !name.isBlank() && (item.path("type").asText("app").equals("app"))) matches.add(Map.of("appId", id, "name", name));
            }
            String target = GameInputs.normalizedName(game);
            var exact = matches.stream().filter(item -> GameInputs.normalizedName(item.get("name")).equals(target)).toList();
            if (exact.size() == 1) appId = exact.getFirst().get("appId");
            else if (matches.size() == 1) appId = matches.getFirst().get("appId");
            else {
                var candidates = matches.stream().limit(5).toList();
                String text = candidates.isEmpty() ? "没有找到匹配游戏，请尝试完整名称、AppID 或商店链接。"
                        : "找到多个游戏，请用 AppID 继续查询：\n" + String.join("\n", candidates.stream().map(item -> item.get("name") + "（" + item.get("appId") + "）").toList());
                return new GameResult(text, Map.of("candidates", candidates, "country", country, "queriedAt", clock.instant().toString()));
            }
        }
        var result = new LinkedHashMap<String, Object>();
        var warnings = new ArrayList<String>();
        result.put("appId", appId); result.put("country", country); result.put("mode", mode);
        result.put("steamUrl", GameInputs.steamUrl(appId)); result.put("heyboxUrl", GameInputs.heyboxUrl(appId));
        result.put("queriedAt", clock.instant().toString());
        String name = "Steam AppID " + appId;
        JsonNode details = null;
        try {
            JsonNode entry = client.get(uri("https://store.steampowered.com/api/appdetails", "appids", appId, "cc", country, "l", "schinese")).path(appId);
            if (!entry.path("success").asBoolean() || !entry.path("data").isObject()) throw new IllegalStateException();
            details = entry.path("data"); name = details.path("name").asText(name);
            result.put("isFree", details.path("is_free").asBoolean());
            result.put("comingSoon", details.path("release_date").path("coming_soon").asBoolean());
            JsonNode price = details.path("price_overview");
            BigDecimal current = PriceHistory.decimal(price.path("final")), initial = PriceHistory.decimal(price.path("initial"));
            if (current != null) result.put("currentPrice", current.movePointLeft(2).stripTrailingZeros().toPlainString());
            if (initial != null) result.put("originalPrice", initial.movePointLeft(2).stripTrailingZeros().toPlainString());
            result.put("currency", PriceHistory.currency(price.path("currency").asText("")));
            result.put("discountPercent", Math.max(0, Math.min(100, price.path("discount_percent").asInt())));
        } catch (RuntimeException error) { if (Thread.currentThread().isInterrupted()) throw error; warnings.add("Steam 商店资料暂时不可用，未提供当前售价"); }
        result.put("name", name);
        List<String> lines = new ArrayList<>(List.of(name + "（" + appId + " · " + country + "）"));
        if (Boolean.TRUE.equals(result.get("isFree"))) lines.add("当前价格：免费游戏");
        else if (result.containsKey("currentPrice")) lines.add("当前价格：" + result.get("currentPrice") + " " + result.get("currency") + "（优惠 " + result.get("discountPercent") + "%）");
        else lines.add(Boolean.TRUE.equals(result.get("comingSoon")) ? "当前价格：尚未发售或未开放预购" : "当前价格：当前地区暂无可用售价");
        if (mode.equals("summary") || mode.equals("history")) {
            try {
                JsonNode response = client.get(uri("https://api.xiaoheihe.cn/game/get_game_prices/history/v2", "appid", appId, "platf", "steam", "cc", country, "days", "720"));
                if (!response.path("status").asText().equals("ok") || !response.path("result").isObject()) throw new IllegalStateException();
                PriceHistory history = PriceHistory.parse(response.path("result"));
                if (history.lowest() != null) {
                    result.put("historicalLow", history.lowest().toPlainString()); result.put("historyCurrency", history.currency()); result.put("historicalLowDate", history.lowestDate());
                    result.put("historicalLowScope", history.explicitLowest() ? "heybox_record" : "observed_720_days");
                    lines.add((history.explicitLowest() ? "小黑盒记录史低：" : "近 720 天记录最低：") + history.lowest().toPlainString() + " " + history.currency() + (history.lowestDate().isBlank() ? "" : "（" + history.lowestDate() + "）"));
                    if (result.containsKey("currentPrice") && !history.currency().isBlank() && history.currency().equals(result.get("currency"))) {
                        BigDecimal difference = new BigDecimal((String) result.get("currentPrice")).subtract(history.lowest());
                        lines.add(difference.signum() == 0 ? "当前价格达到已记录史低。" : difference.signum() < 0 ? "当前价格低于小黑盒已有史低记录。" : "当前价格比记录最低高 " + difference.stripTrailingZeros().toPlainString() + " " + history.currency());
                    }
                } else lines.add("历史最低价：暂无记录");
                if (mode.equals("history")) {
                    var sales = history.sales().reversed().stream().limit(5).toList();
                    result.put("sales", sales); result.put("historyDays", 720);
                    for (var sale : sales) lines.add(sale.start() + " 至 " + (sale.end().isEmpty() ? "记录末尾仍为促销价" : sale.end()) + "：最低 " + sale.lowest().toPlainString() + " " + history.currency() + "，最大优惠 " + sale.discount() + "%");
                    lines.add("促销区间由历史价格点推导，不代表商店公布的精确截止时间。");
                }
            } catch (RuntimeException error) { if (Thread.currentThread().isInterrupted()) throw error; warnings.add("小黑盒历史价格暂时不可用，未提供史低或促销推断"); }
        }
        if (mode.equals("regions")) {
            try {
                JsonNode response = client.get(uri("https://api.xiaoheihe.cn/game/get_game_global_prices/", "steam_appid", appId, "lang", "zh-cn", "os_type", "web", "offset", "0", "limit", "100"));
                if (!response.path("status").asText("ok").equals("ok") || !response.path("result").path("prices").isArray()) throw new IllegalStateException();
                var prices = new LinkedHashMap<String, Map<String, String>>();
                for (JsonNode item : response.path("result").path("prices")) {
                    BigDecimal value = PriceHistory.decimal(item.path("current"));
                    String code = item.path("cc").asText().toUpperCase(Locale.ROOT);
                    if (value != null && code.matches("[A-Z]{2}")) prices.putIfAbsent(code, Map.of("country", code, "name", item.path("name").asText(code), "priceCny", value.toPlainString()));
                }
                var ranked = prices.values().stream().sorted(Comparator.comparing(item -> new BigDecimal(item.get("priceCny")))).limit(10).toList();
                result.put("regions", ranked);
                for (var price : ranked) lines.add(price.get("name") + "（" + price.get("country") + "）：约 " + price.get("priceCny") + " CNY");
                if (ranked.isEmpty()) lines.add("暂无可用区价记录。");
                lines.add("区价按小黑盒提供的人民币折算值排列；结算价格与购买资格以商店为准。");
            } catch (RuntimeException error) { if (Thread.currentThread().isInterrupted()) throw error; warnings.add("小黑盒区价暂时不可用"); }
        }
        if (mode.equals("info")) {
            if (details != null) {
                result.put("releaseDate", details.path("release_date").path("date").asText("未知"));
                result.put("developers", strings(details.path("developers"))); result.put("publishers", strings(details.path("publishers")));
                result.put("description", details.path("short_description").asText("").replaceAll("<[^>]*>", ""));
                lines.add("发行日期：" + result.get("releaseDate")); lines.add("开发商：" + String.join("、", strings(details.path("developers"))));
                lines.add("发行商：" + String.join("、", strings(details.path("publishers")))); lines.add((String) result.get("description"));
            }
            try {
                JsonNode players = client.get(uri("https://api.steampowered.com/ISteamUserStats/GetNumberOfCurrentPlayers/v1/", "appid", appId)).path("response");
                if (players.path("result").asInt() != 1 || !players.path("player_count").canConvertToLong() || players.path("player_count").asLong() < 0) throw new IllegalStateException();
                result.put("onlinePlayers", players.path("player_count").asLong()); lines.add("Steam 当前在线：" + result.get("onlinePlayers"));
            } catch (RuntimeException error) { if (Thread.currentThread().isInterrupted()) throw error; warnings.add("Steam 实时在线人数暂时不可用"); }
        }
        if (details == null && result.keySet().stream().noneMatch(Set.of("historicalLow", "regions", "onlinePlayers")::contains)) throw new IllegalStateException("游戏数据暂时无法获取，请稍后重试或确认 AppID 与地区");
        result.put("warnings", List.copyOf(warnings)); lines.addAll(warnings);
        lines.add("Steam：" + result.get("steamUrl")); lines.add("小黑盒：" + result.get("heyboxUrl"));
        lines.add("查询时间：" + result.get("queriedAt") + "；结果最多缓存 2 分钟，价格以实际结算为准。");
        return new GameResult(String.join("\n", lines), result);
    }

    private static List<String> strings(JsonNode array) { var values = new ArrayList<String>(); for (JsonNode item : array) if (item.isTextual()) values.add(item.asText()); return List.copyOf(values); }
    public static URI uri(String base, String... params) {
        var pairs = new ArrayList<String>();
        for (int i = 0; i < params.length; i += 2) pairs.add(URLEncoder.encode(params[i], StandardCharsets.UTF_8) + "=" + URLEncoder.encode(params[i + 1], StandardCharsets.UTF_8));
        return URI.create(base + "?" + String.join("&", pairs));
    }
}
