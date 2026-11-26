package online.yudream.plugin.gameassistant.application;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.plugin.gameassistant.domain.GameInputs;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public final class GameSettingsService {
    public record Settings(boolean steamEnabled, boolean epicEnabled, String defaultCountry) {
        public Settings { defaultCountry = GameInputs.country(defaultCountry); }
    }
    public record GroupSettings(String connectionId, String channelId, boolean linkPreview, boolean epicPush) {
        public GroupSettings {
            connectionId = GameInputs.text(connectionId, 200); channelId = GameInputs.text(channelId, 200);
            if (connectionId.isBlank() || channelId.isBlank()) throw new IllegalArgumentException("请选择机器人连接和群聊");
        }
    }
    private final PluginDocumentStore documents;
    public GameSettingsService(PluginDocumentStore documents) { this.documents = documents; }
    public Settings get() {
        var doc = documents.findById("settings", "global").orElse(Map.of());
        return new Settings(!Boolean.FALSE.equals(doc.get("steamEnabled")), !Boolean.FALSE.equals(doc.get("epicEnabled")), (String) doc.getOrDefault("defaultCountry", "CN"));
    }
    public Settings save(Settings settings) { documents.save("settings", "global", Map.of("steamEnabled", settings.steamEnabled, "epicEnabled", settings.epicEnabled, "defaultCountry", settings.defaultCountry)); return settings; }
    public GroupSettings group(String connection, String channel) {
        var doc = documents.findById("group-settings", key(connection, channel)).orElse(Map.of());
        return new GroupSettings(connection, channel, Boolean.TRUE.equals(doc.get("linkPreview")), Boolean.TRUE.equals(doc.get("epicPush")));
    }
    public GroupSettings save(GroupSettings group) {
        documents.save("group-settings", key(group.connectionId, group.channelId), Map.of("connectionId", group.connectionId, "channelId", group.channelId, "linkPreview", group.linkPreview, "epicPush", group.epicPush));
        return group;
    }
    public List<GroupSettings> pushGroups() {
        var result = new ArrayList<GroupSettings>();
        for (int page = 1; ; page++) {
            var rows = documents.findByField("group-settings", "epicPush", true, page, 100);
            for (var row : rows) result.add(new GroupSettings((String) row.get("connectionId"), (String) row.get("channelId"), Boolean.TRUE.equals(row.get("linkPreview")), true));
            if (rows.size() < 100) break;
        }
        return List.copyOf(result);
    }
    public String delivered(String connection, String channel) { return (String) documents.findById("epic-delivery", key(connection, channel)).orElse(Map.of()).getOrDefault("fingerprint", ""); }
    public void delivered(String connection, String channel, String fingerprint) { documents.save("epic-delivery", key(connection, channel), Map.of("fingerprint", fingerprint)); }
    public static String key(String connection, String channel) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((GameInputs.text(connection, 200) + "\n" + GameInputs.text(channel, 200)).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
