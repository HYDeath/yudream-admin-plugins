package online.yudream.base.plugin.rewarddelivery.application;

import online.yudream.base.plugin.rewarddelivery.infrastructure.GameRewardRepository;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 礼包内容：尘枢珠、控制台指令、物品。字段名与旧官网和游戏内礼包编辑器一致。 */
public final class GameKits {
    public static final String NEWBIE = "newbie", TRIPLE = "triple", INVITE = "invite";
    private static final Map<String, String> TITLES = Map.of(NEWBIE, "新手礼包", TRIPLE, "三连礼包");
    private final GameRewardRepository repository;

    public GameKits(GameRewardRepository repository) { this.repository = repository; }

    public List<Map<String, Object>> list() { return List.of(view(NEWBIE), view(TRIPLE)); }

    public Map<String, Object> view(String key) {
        Map<String, Object> out = new LinkedHashMap<>(Map.of("kit_key", key, "title", TITLES.get(key), "vault_amount", 0, "items", List.of(), "commands", List.of()));
        repository.kit(key).ifPresent(saved -> { for (String field : List.of("title", "vault_amount", "items", "commands")) if (saved.get(field) != null) out.put(field, saved.get(field)); });
        return out;
    }

    /** 没配置内容的礼包不发，免得玩家的领取机会被空礼包用掉。 */
    public static boolean empty(Map<String, Object> kit) { return steps(kit).isEmpty(); }

    /** 发放步骤，顺序和编号固定；游戏端逐步记账，断线后只补没做完的。 */
    public static List<String> steps(Map<String, Object> kit) {
        var steps = new ArrayList<String>();
        if (number(kit.get("vault_amount")) > 0) steps.add("vault");
        for (int i = 0; i < list(kit.get("commands")).size(); i++) steps.add("cmd:" + i);
        if (!list(kit.get("items")).isEmpty()) steps.add("items");
        return List.copyOf(steps);
    }

    public Map<String, Object> save(Map<String, Object> body) {
        String key = String.valueOf(body.getOrDefault("kit_key", ""));
        if (key.startsWith("triple")) key = TRIPLE;
        if (!TITLES.containsKey(key)) throw new IllegalArgumentException("只能保存新手礼包和三连礼包；教程视频奖励没有开放");
        long amount = number(body.get("vault_amount"));
        if (amount < 0 || amount > 10_000_000) throw new IllegalArgumentException("尘枢珠数量无效");
        var commands = new ArrayList<Map<String, Object>>();
        for (Object entry : list(body.get("commands"))) {
            String command = entry instanceof Map<?, ?> map ? text(map.get("command")) : text(entry), note = entry instanceof Map<?, ?> map ? text(map.get("note")) : "";
            // 旧写法「指令 | 备注」
            int bar = entry instanceof String ? command.indexOf('|') : -1;
            if (bar > 0) { note = command.substring(bar + 1).trim(); command = command.substring(0, bar).trim(); }
            if (command.startsWith("/")) command = command.substring(1);
            if (command.isBlank()) continue;
            if (command.length() > 500 || note.length() > 200 || command.chars().anyMatch(c -> c < 32)) throw new IllegalArgumentException("礼包指令过长或含有换行");
            commands.add(Map.of("command", command, "note", note));
        }
        var items = new ArrayList<String>();
        for (Object entry : list(body.get("items"))) {
            String value = text(entry);
            try { if (Base64.getDecoder().decode(value).length == 0) throw new IllegalArgumentException(); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("礼包物品数据无效"); }
            items.add(value);
        }
        if (commands.size() > 20 || items.size() > 36 || items.stream().mapToInt(String::length).sum() > 1_000_000) throw new IllegalArgumentException("礼包内容过多");
        String title = text(body.get("title"));
        Map<String, Object> kit = new LinkedHashMap<>();
        kit.put("title", title.isBlank() ? TITLES.get(key) : title.substring(0, Math.min(60, title.length())));
        kit.put("vault_amount", (int) amount);
        kit.put("commands", commands);
        kit.put("items", items);
        kit.put("updatedAt", System.currentTimeMillis());
        repository.saveKit(key, kit);
        return view(key);
    }

    /** 邀请奖励的内容固定，不走礼包编辑器。 */
    static Map<String, Object> invite(String title, int vault, int points) {
        return Map.of("kit_key", INVITE, "title", title, "vault_amount", vault, "items", List.of(),
                "commands", points > 0 ? List.of(Map.of("command", "points give {player} " + points, "note", points + " 星枢玉")) : List.of());
    }
    static List<?> list(Object value) { return value instanceof List<?> list ? list : List.of(); }
    static long number(Object value) { return value instanceof Number number ? number.longValue() : 0; }
    private static String text(Object value) { return value == null ? "" : String.valueOf(value).trim(); }
}
