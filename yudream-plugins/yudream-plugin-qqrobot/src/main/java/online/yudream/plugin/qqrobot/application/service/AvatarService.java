package online.yudream.plugin.qqrobot.application.service;

import java.util.LinkedHashMap;
import java.util.Locale;

/** Bounded cache populated exclusively by authenticated game bridges. */
public class AvatarService {
    private record Cached(String source, boolean slim, SkinViews views) {}
    private record PlayerKey(String server, String name) {}
    private final LinkedHashMap<PlayerKey, Cached> players = new LinkedHashMap<>(32, .75f, true);
    private final boolean enabled;
    public AvatarService(boolean enabled) { this.enabled = enabled; }

    public synchronized void remember(String server, String player, String texture, boolean slim) {
        if (!enabled || player == null || player.isBlank() || player.length() > 64) return;
        var key = new PlayerKey(server, player.toLowerCase(Locale.ROOT));
        if (texture.isEmpty()) { players.remove(key); return; }
        var existing = players.get(key);
        if (existing != null && existing.slim == slim && existing.source.equals(texture)) return;
        var views = SkinViews.decode(texture, slim);
        if (views == SkinViews.EMPTY) return;
        players.put(key, new Cached(texture, slim, views));
        if (players.size() > 512) players.remove(players.keySet().iterator().next());
    }

    private synchronized SkinViews lookup(String server, String player) {
        if (player == null) return SkinViews.EMPTY;
        String name = player.toLowerCase(Locale.ROOT);
        if (server == null || server.isBlank()) {
            Cached match = null;
            for (var entry : players.entrySet()) {
                if (!entry.getKey().name().equals(name)) continue;
                if (match != null && !match.equals(entry.getValue())) return SkinViews.EMPTY;
                match = entry.getValue();
            }
            return match == null ? SkinViews.EMPTY : match.views;
        }
        var value = players.get(new PlayerKey(server, name));
        return value == null ? SkinViews.EMPTY : value.views;
    }

    public String head(String player) { return head("", player); }
    public String body(String player) { return body("", player); }
    public String head(String server, String player) { return lookup(server, player).head(); }
    public String body(String server, String player) { return lookup(server, player).body(); }
    public String views(String server, String player) { return lookup(server, player).views(); }
}
