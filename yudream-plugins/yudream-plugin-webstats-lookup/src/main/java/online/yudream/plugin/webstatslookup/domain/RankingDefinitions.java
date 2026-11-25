package online.yudream.plugin.webstatslookup.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Legacy ranking definitions published by YG-WebStats.
 *
 * <p>Keys and order are fixed by the game plugin's payload; the old website's sidebar groups
 * are rebuilt from them so the page keeps its original structure.</p>
 */
public final class RankingDefinitions {
    public record Definition(String key, String title, String group, String unit) {}

    public static final List<Definition> ALL = List.of(
            new Definition("mob_kills", "击杀怪物", "击杀榜", "次"),
            new Definition("player_kills", "击杀玩家", "击杀榜", "次"),
            new Definition("deaths", "死亡榜", "生存统计", "次"),
            new Definition("balance", "尘枢珠榜", "经济榜", "尘枢珠"),
            new Definition("fly_distance", "飞行距离", "距离榜", "米"),
            new Definition("swim_distance", "游泳距离", "距离榜", "米"),
            new Definition("walk_distance", "行走距离", "距离榜", "米"),
            new Definition("mined_stone", "石头挖掘", "挖掘榜", "块"),
            new Definition("mined_coal", "煤矿挖掘", "挖掘榜", "块"),
            new Definition("mined_copper", "铜矿挖掘", "挖掘榜", "块"),
            new Definition("mined_iron", "铁矿挖掘", "挖掘榜", "块"),
            new Definition("mined_diamond", "钻石矿挖掘", "挖掘榜", "块"),
            new Definition("mined_ancient_debris", "远古残骸挖掘", "挖掘榜", "块"),
            new Definition("mined_emerald", "绿宝石矿挖掘", "挖掘榜", "块"),
            new Definition("mined_gold", "金矿挖掘", "挖掘榜", "块"),
            new Definition("play_time", "在线时长", "生存统计", "小时"));

    public static final Set<String> KEYS = ALL.stream().map(Definition::key)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    private RankingDefinitions() {}

    public static Definition of(String key) {
        for (Definition definition : ALL) {
            if (definition.key().equals(key)) return definition;
        }
        return ALL.getFirst();
    }

    public static List<Map<String, Object>> meta() {
        return ALL.stream().map(definition -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", definition.key());
            item.put("title", definition.title());
            item.put("group", definition.group());
            item.put("unit", definition.unit());
            return item;
        }).toList();
    }

    public static String display(Object value, String unit) {
        long number = value instanceof Number numeric ? numeric.longValue() : 0L;
        String formatted = String.format("%,d", number);
        return unit == null || unit.isBlank() ? formatted : formatted + " " + unit;
    }
}
