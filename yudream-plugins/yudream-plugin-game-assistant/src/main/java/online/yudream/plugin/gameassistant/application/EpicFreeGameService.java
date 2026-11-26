package online.yudream.plugin.gameassistant.application;

import com.fasterxml.jackson.databind.JsonNode;
import online.yudream.plugin.gameassistant.domain.GameInputs;
import online.yudream.plugin.gameassistant.infrastructure.GameJsonClient;
import java.time.*;
import java.util.*;

public final class EpicFreeGameService {
    public static final String ENDPOINT = "https://store-site-backend-static.ak.epicgames.com/freeGamesPromotions";
    private final GameJsonClient client;
    private final Clock clock;
    private final GameCache cache;
    public EpicFreeGameService(GameJsonClient client, Clock clock) { this.client = client; this.clock = clock; cache = new GameCache(clock); }

    public GameResult query(String requestedCountry, boolean upcoming) {
        String country = GameInputs.country(requestedCountry);
        return cache.get(country + ":" + upcoming, Duration.ofMinutes(2),
                () -> parse(client.get(SteamGameService.uri(ENDPOINT, "locale", "zh-CN", "country", country, "allowCountries", country)), country, upcoming),
                result -> Instant.parse((String) result.data().get("validUntil")));
    }

    public GameResult parse(JsonNode payload, String country, boolean includeUpcoming) {
        JsonNode elements = payload.path("data").path("Catalog").path("searchStore").path("elements");
        if (!elements.isArray()) throw new IllegalStateException("Epic 免费游戏数据格式不可用");
        Instant now = clock.instant();
        var offers = new LinkedHashMap<String, Map<String, Object>>();
        Instant validUntil = now.plusSeconds(120);
        for (JsonNode game : elements) {
            // Include hidden upcoming offers in expiry so current-only queries refresh at their start.
            for (String kind : List.of("promotionalOffers", "upcomingPromotionalOffers")) {
                for (JsonNode group : game.path("promotions").path(kind)) for (JsonNode offer : group.path("promotionalOffers")) {
                    for (String field : List.of("startDate", "endDate")) {
                        try {
                            Instant boundary = Instant.parse(offer.path(field).asText());
                            if (boundary.isAfter(now) && boundary.isBefore(validUntil)) validUntil = boundary;
                        } catch (DateTimeException ignored) { /* Ignore malformed windows. */ }
                    }
                }
            }
            collect(game, game.path("promotions").path("promotionalOffers"), false, now, offers);
            if (includeUpcoming) collect(game, game.path("promotions").path("upcomingPromotionalOffers"), true, now, offers);
        }
        var games = offers.values().stream().sorted(Comparator.comparing(item -> (String) item.get("start"))).limit(30).toList();
        List<String> lines = new ArrayList<>(List.of("Epic 免费游戏（" + country + "）"));
        if (games.isEmpty()) lines.add("当前没有可确认的限时免费游戏。");
        for (var game : games) {
            lines.add((game.get("status").equals("current") ? "正在免费：" : "即将免费：") + game.get("title"));
            lines.add("领取时段：" + game.get("start") + " 至 " + game.get("end")); lines.add((String) game.get("url"));
        }
        lines.add("来源：Epic Games Store；查询时间：" + now + "，最多缓存 2 分钟。地区可用性和领取结果以商店为准。");
        return new GameResult(String.join("\n", lines), Map.of("country", country, "games", games, "queriedAt", now.toString(), "validUntil", validUntil.toString(), "source", "Epic Games Store"));
    }

    private static void collect(JsonNode game, JsonNode groups, boolean future, Instant now, Map<String, Map<String, Object>> output) {
        for (JsonNode group : groups) for (JsonNode offer : group.path("promotionalOffers")) {
            JsonNode discount = offer.path("discountSetting");
            if (!discount.path("discountPercentage").isNumber() || discount.path("discountPercentage").decimalValue().signum() != 0) continue;
            if (!discount.path("discountType").asText("PERCENTAGE").equals("PERCENTAGE")) continue;
            try {
                Instant start = Instant.parse(offer.path("startDate").asText()), end = Instant.parse(offer.path("endDate").asText());
                if (!end.isAfter(start) || !end.isAfter(now)) continue;
                if (future ? !start.isAfter(now) : start.isAfter(now)) continue;
                // A promotion alone is insufficient: paid discounts must never be advertised as free.
                if (!future && (!game.path("price").path("totalPrice").path("discountPrice").isNumber()
                        || game.path("price").path("totalPrice").path("discountPrice").decimalValue().signum() != 0)) continue;
                String slug = "";
                for (JsonNode mapping : game.path("catalogNs").path("mappings")) if (mapping.path("pageType").asText().equals("productHome")) { slug = mapping.path("pageSlug").asText(); break; }
                if (slug.isBlank()) slug = game.path("productSlug").asText(game.path("urlSlug").asText(""));
                String url = slug.matches("[A-Za-z0-9][A-Za-z0-9_/-]{0,300}") && !slug.contains("..") ? "https://store.epicgames.com/zh-CN/p/" + slug : "https://store.epicgames.com/zh-CN/free-games";
                String id = game.path("namespace").asText() + ":" + game.path("id").asText() + ":" + start;
                output.putIfAbsent(id, Map.of("id", id, "title", game.path("title").asText("未知游戏"), "description", game.path("description").asText(""), "start", start.toString(), "end", end.toString(), "status", future ? "upcoming" : "current", "url", url));
            } catch (DateTimeException ignored) { /* An invalid promotion window cannot prove a free offer. */ }
        }
    }
}
