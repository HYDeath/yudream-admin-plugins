package online.yudream.plugin.websitebridge.application;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import online.yudream.plugin.websitebridge.infrastructure.BridgeRepository;

/** Anonymous read side: site status, staff wall and build gallery. */
public final class PublicBridgeService {
    private final BridgeRepository repository;
    private final ContentImportService content;
    private final SettingsService settings;

    private volatile Cached cached;

    private record Cached(String host, int port, long at, ServerPing.Result result) {}

    public PublicBridgeService(BridgeRepository repository, ContentImportService content, SettingsService settings) {
        this.repository = repository;
        this.content = content;
        this.settings = settings;
    }

    /**
     * Legacy {@code /api/server-status}: {@code {online, players, max}}.
     *
     * <p>Ping results are cached for the configured TTL so a public page refresh cannot turn into a
     * denial-of-service against the game server.</p>
     */
    public Map<String, Object> serverStatus() {
        Map<String, Object> target = repository.find(BridgeRepository.META, "status-target")
                .orElseGet(LinkedHashMap::new);
        String host = String.valueOf(target.getOrDefault("host", "")).trim();
        int port = intOf(target.getOrDefault("port", 25565));
        if (host.isEmpty()) {
            return Map.of("online", false, "players", 0, "max", 0, "configured", false);
        }
        long ttlMillis = Math.max(5, settings.integer("status.cacheSeconds")) * 1000L;
        long now = System.currentTimeMillis();
        Cached snapshot = cached;
        if (snapshot == null || !snapshot.host().equals(host) || snapshot.port() != port
                || now - snapshot.at() > ttlMillis) {
            ServerPing.Result result = ServerPing.ping(host, port,
                    Math.max(500, settings.integer("status.timeoutMillis")), 32768);
            snapshot = new Cached(host, port, now, result);
            cached = snapshot;
        }
        ServerPing.Result result = snapshot.result();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("online", result.online());
        view.put("players", result.players());
        view.put("max", result.max());
        view.put("configured", true);
        if (result.version() != null) view.put("version", result.version());
        return view;
    }

    public List<Map<String, Object>> staff() {
        return content.staff();
    }

    public List<Map<String, Object>> gallery() {
        return content.gallery();
    }

    public Map<String, Object> status() {
        Map<String, Object> meta = repository.meta().orElseGet(LinkedHashMap::new);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("staffGroups", repository.count(BridgeRepository.ROSTER));
        result.put("galleryItems", repository.count(BridgeRepository.GALLERY));
        result.put("staffImportedAt", meta.get("staffAt"));
        result.put("galleryImportedAt", meta.get("galleryAt"));
        result.put("statusTarget", repository.find(BridgeRepository.META, "status-target").orElse(null));
        return result;
    }

    private static int intOf(Object value) {
        if (value instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (RuntimeException malformed) {
            return 25565;
        }
    }
}
