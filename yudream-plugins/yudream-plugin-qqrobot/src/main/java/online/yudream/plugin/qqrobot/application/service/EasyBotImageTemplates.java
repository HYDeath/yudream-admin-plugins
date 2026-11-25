package online.yudream.plugin.qqrobot.application.service;

import online.yudream.plugin.qqrobot.domain.ImageTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EasyBotImageTemplates {
    static final String ONLINE = "easybot-online";
    static final String STATISTICS = "easybot-statistics";
    static final String PERFORMANCE = "easybot-performance";
    private static final String SOURCE = "https://github.com/BaizhouziYou/easybot-image-templates";

    private EasyBotImageTemplates() {}

    public static String originalPage(String id, boolean settings) {
        if (!List.of(ONLINE, STATISTICS, PERFORMANCE).contains(id)) {
            throw QqRobotException.notFound("没有对应的原版模板");
        }
        return read("original/" + id.substring("easybot-".length()) + (settings ? "-settings.html" : "-index.html"));
    }

    public static byte[] originalAsset(String name) {
        if (!name.matches("(?:online|statistics|performance)-(?:app\\.js|config\\.js|settings\\.js|style\\.css|settings\\.css)"
                + "|html2canvas\\.min\\.js|liquidGL\\.js|NotoSansSC-Regular\\.woff2|SourceHanSansCN-Regular\\.woff2"
                + "|(?:NotoSansSC|SourceHanSans|html2canvas|liquid-gl)-LICENSE\\.txt")) {
            throw QqRobotException.notFound("模板资源不存在");
        }
        try (var input = EasyBotImageTemplates.class.getResourceAsStream("/easybot-templates/original/" + name)) {
            if (input == null) throw QqRobotException.notFound("模板资源不存在");
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取模板资源", exception);
        }
    }

    static List<ImageTemplate> all() {
        return List.of(template(ONLINE, "服务器在线列表", "1.2.0", "在线人数与跨服玩家名册"),
                template(STATISTICS, "玩家统计资料卡", "1.1.3", "游戏统计与角色头像"),
                template(PERFORMANCE, "服务器性能监控", "1.1.1", "实时桥接指标"));
    }

    private static ImageTemplate template(String id, String name, String version, String description) {
        String resource = id.substring("easybot-".length());
        String html = read(resource + ".html").replace("/* TEMPLATE_CSS */", read(resource + ".css"));
        return new ImageTemplate(id, name, version, description + " · 基于 EasyBot Image Templates",
                "BaiZhouziYou", "EasyBot 图库", List.of("EasyBot", "原版主题"),
                "", "", html, 880, Map.of("sourceUrl", SOURCE), Instant.EPOCH, Instant.EPOCH);
    }

    static Map<String, Object> statistics(Map<String, Object> variables) {
        var scope = new LinkedHashMap<>(variables);
        scope.putIfAbsent("player", "Steve");
        if (!(scope.get("avatar") instanceof String avatar) || !avatar.startsWith("data:image/")) {
            scope.put("avatar", "");
        }
        if (scope.get("metrics") instanceof List<?> values) {
            scope.put("metricCount", values.size());
            return scope;
        }
        List<Map<String, Object>> metrics = List.of(
                metric("游玩时间", scope.get("papi.statistic_time_played"), ""),
                metric("死亡次数", scope.get("papi.statistic_deaths"), "次"),
                metric("击杀生物", scope.get("papi.statistic_mob_kills"), "次"),
                metric("击杀玩家", scope.get("papi.statistic_player_kills"), "次"));
        scope.put("metrics", metrics);
        scope.put("metricCount", metrics.size());
        return scope;
    }

    static Map<String, Object> statisticsInputs(Map<String, Object> variables) {
        var scope = new LinkedHashMap<>(variables);
        scope.putIfAbsent("player", "Steve");
        for (String key : List.of("time_played", "deaths", "mob_kills", "player_kills")) {
            scope.putIfAbsent("papi.statistic_" + key, "—");
        }
        return scope;
    }

    static Map<String, Object> performance(List<Map<String, Object>> state) {
        var servers = state.stream().map(server -> Map.of(
                "name", server.getOrDefault("serverName", "服务器"),
                "online", server.getOrDefault("online", "—"),
                "metrics", List.of(
                        metric("TPS", server.get("tps"), ""),
                        metric("平均刻耗时", server.get("mspt"), "ms"),
                        metric("堆内存", server.get("heapUsedMiB"), "MiB"),
                        metric("在线人数", server.get("online"), "人")))).toList();
        return Map.of("servers", servers, "status", servers.isEmpty() ? "桥接离线" : "已连接",
                "updated", LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                "metricCount", 4, "serverCount", servers.size());
    }

    private static Map<String, Object> metric(String label, Object value, String unit) {
        return Map.of("label", label, "value", value == null || String.valueOf(value).isBlank() ? "—" : value, "unit", unit);
    }

    private static String read(String file) {
        try (var input = EasyBotImageTemplates.class.getResourceAsStream("/easybot-templates/" + file)) {
            if (input == null) throw new IllegalStateException("缺少图片模板资源：" + file);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取图片模板：" + file, exception);
        }
    }
}
