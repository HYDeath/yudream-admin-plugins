package online.yudream.plugin.qqrobot.application.service;

import online.yudream.plugin.qqrobot.bridge.BridgeHub;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「服务器在线列表」的数据装配。
 *
 * <p>服务器台账不在这里维护：名称、启用状态、子服拓扑来自
 * {@code minecraft-server} 插件的 {@code PluginMinecraftService}。本类只做两件事：</p>
 * <ol>
 *   <li>按模板配置里的保留/排除名单过滤，并决定是否只显示有人的服务器；</li>
 *   <li>把在线人数与玩家名补上。人数优先取服务端桥接的实时快照（它直接来自
 *       Bukkit 的在线列表），桥接没连上时退回 {@code minecraft-server} 的子服在线数。</li>
 * </ol>
 *
 * <p>桥接是可选依赖：没有安装服务端插件时，列表仍然能按子服人数出图，只是没有
 * 玩家名册。</p>
 */
public class ServerListData {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    /** 由启动阶段注入；{@code null} 表示没有 minecraft-server 插件。 */
    @FunctionalInterface
    public interface ServerDirectory {
        List<ServerEntry> servers();
    }

    public record ServerEntry(String id, String name, String edition, boolean enabled,
                              List<SubServer> subServers) {
        public ServerEntry {
            subServers = subServers == null ? List.of() : List.copyOf(subServers);
        }
    }

    public record SubServer(String name, int online) {
    }

    private final ServerDirectory directory;
    private BridgeHub bridge;

    public ServerListData(ServerDirectory directory) {
        this.directory = directory;
    }

    public void attachBridge(BridgeHub bridge) {
        this.bridge = bridge;
    }

    /**
     * 生成模板变量。{@code settings} 为空时按默认配置出全量列表。
     *
     * @param settings 模板的结构化配置（标题、筛选、显示开关等）
     */
    public Map<String, Object> variables(Map<String, Object> settings) {
        Map<String, Object> config = ServerListSchema.merge(settings, null);
        var catalog = directory == null ? null : directory.servers();
        Map<String, ServerEntry> entries = new LinkedHashMap<>();
        if (catalog != null) catalog.forEach(entry -> entries.put(entry.id(), entry));
        Map<String, Map<String, Object>> snapshots = new LinkedHashMap<>();
        if (bridge != null) {
            for (var snapshot : bridge.snapshot()) {
                String id = String.valueOf(snapshot.getOrDefault("serverId", ""));
                if (id.isBlank()) continue;
                snapshots.put(id, snapshot);
                entries.putIfAbsent(id, new ServerEntry(id,
                        String.valueOf(snapshot.getOrDefault("serverName", id)), "Java", true, List.of()));
            }
        }
        List<String> included = strings(config.get("includedServers"));
        List<String> excluded = strings(config.get("excludedServers"));
        boolean onlyOnline = flag(config, "showOnlyOnline", true);
        boolean showPlayers = flag(config, "showPlayerList", true);

        List<Map<String, Object>> servers = new ArrayList<>();
        int total = 0;
        int reported = 0;
        for (ServerEntry entry : entries.values()) {
            if (!entry.enabled() || matches(excluded, entry)) {
                continue;
            }
            if (!included.isEmpty() && !matches(included, entry)) {
                continue;
            }
            var snapshot = snapshots.getOrDefault(entry.id(), Map.of());
            Object roster = snapshot.getOrDefault("onlinePlayers", snapshot.get("players"));
            List<String> names = roster instanceof List<?> list ? list.stream()
                    .filter(String.class::isInstance).map(String.class::cast)
                    .map(String::strip).filter(name -> !name.isEmpty()).toList() : List.of();
            if (showPlayers && bridge != null) bridge.avatars().prefetch(names);
            List<Map<String, Object>> players = showPlayers ? names.stream()
                    .map(name -> Map.<String, Object>of("name", name, "avatar", bridge == null ? ""
                            : bridge.avatars().head(entry.id(), name))).toList() : List.of();
            Integer online = onlineCount(entry, roster instanceof List<?>, names.size(), snapshot);
            boolean connected = snapshots.containsKey(entry.id());
            if (onlyOnline && !connected && (online == null || online == 0)) {
                continue;
            }
            if (online != null) {
                total += online;
                reported++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", entry.id());
            row.put("name", entry.name());
            row.put("online", online == null ? "—" : online.toString());
            row.put("onlineKnown", online != null);
            row.put("connected", connected);
            row.put("edition", entry.edition());
            row.put("stateClass", online != null && online > 0 ? "on" : "off");
            row.put("players", players);
            // 模板里没有 if/else，空名册用一行提示占位，避免空白卡片。
            row.put("emptyHint", players.isEmpty() && showPlayers && online != null
                    ? (online == 0 ? "暂无玩家在线" : "暂无玩家名单") : "");
            servers.add(row);
        }

        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("title", text(config, "title", "服务器在线列表"));
        variables.put("site", text(config, "site", ""));
        boolean partial = reported < servers.size();
        variables.put("total", partial ? (reported == 0 ? "—" : total + "+") : String.valueOf(total));
        variables.put("serverCount", servers.size());
        variables.put("servers", servers);
        variables.put("updated", LocalTime.now(EasyBotImageTemplates.BEIJING).format(TIME));
        variables.put("status", partial ? reported + "/" + servers.size() + " 服已上报" : servers.isEmpty() ? "无在线" : "正常");
        return variables;
    }

    private static Integer onlineCount(ServerEntry entry, boolean hasRoster, int rosterSize, Map<String, Object> snapshot) {
        if (snapshot.get("online") instanceof Number count && count.intValue() >= 0) return count.intValue();
        if (hasRoster) return rosterSize;
        if (entry.subServers().isEmpty() || entry.subServers().stream().anyMatch(sub -> sub.online() < 0)) return null;
        return entry.subServers().stream().mapToInt(SubServer::online).sum();
    }

    private static boolean matches(List<String> keys, ServerEntry entry) {
        return keys.stream().anyMatch(key -> key.equalsIgnoreCase(entry.id())
                || key.equalsIgnoreCase(entry.name()));
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().map(String::valueOf).map(String::trim)
                .filter(item -> !item.isEmpty()).toList();
    }

    private static String text(Map<String, Object> settings, String key, String fallback) {
        Object value = settings.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value);
    }

    private static boolean flag(Map<String, Object> settings, String key, boolean fallback) {
        Object value = settings.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }
}
