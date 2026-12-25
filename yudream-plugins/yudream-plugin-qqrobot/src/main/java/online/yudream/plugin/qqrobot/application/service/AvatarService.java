package online.yudream.plugin.qqrobot.application.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 玩家头像和立绘：优先用已认证的游戏服上报的皮肤，没有上报时从官网皮肤库取。 */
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

    /** 官网皮肤库里该玩家在游戏中实际显示的皮肤。 */
    public record Skin(byte[] png, boolean slim) {}

    private record Loaded(SkinViews views, long expiresAt) {}
    private record Loading(java.util.concurrent.CompletableFuture<Void> done, long startedAt) {}

    /** 每个玩家最多让出图等这么久；没取到的在后台继续，下次出图就有。 */
    static final long WAIT_MS = 3_000;
    private static final long FRESH_MS = 10 * 60_000, MISSING_MS = 60_000;
    private final Map<String, Loaded> library = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Loading> loading = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.Semaphore readers = new java.util.concurrent.Semaphore(8);
    private volatile java.util.function.Function<String, java.util.Optional<Skin>> source;

    /** 游戏服没有上报皮肤时改从官网皮肤库取；source 可能联网，在独立线程里调用。 */
    public void attachLibrary(java.util.function.Function<String, java.util.Optional<Skin>> source) {
        this.source = source;
    }

    /** 出图前先同时开始取，免得一个一个等。 */
    public void prefetch(java.util.Collection<String> players) {
        players.forEach(this::refresh);
    }

    private void refresh(String player) {
        if (!enabled || source == null || player == null || !player.matches("[\\p{L}\\p{N}_]{1,16}")) return;
        String key = player.toLowerCase(Locale.ROOT);
        Loaded known = library.get(key);
        if (known != null && known.expiresAt() > System.currentTimeMillis()) return;
        var started = new Loading(new java.util.concurrent.CompletableFuture<>(), System.currentTimeMillis());
        if (loading.putIfAbsent(key, started) != null) return;
        Thread.startVirtualThread(() -> {
            SkinViews views = SkinViews.EMPTY;
            try {
                readers.acquire();
                try {
                    views = source.apply(player).map(skin -> SkinViews.decode("data:image/png;base64,"
                            + java.util.Base64.getEncoder().encodeToString(skin.png()), skin.slim())).orElse(SkinViews.EMPTY);
                } finally {
                    readers.release();
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | LinkageError error) {
                System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "读取皮肤库头像失败: {0}", error.toString());
            } finally {
                boolean found = views != SkinViews.EMPTY;
                if (library.size() > 1024) library.clear();
                library.put(key, new Loaded(found || known == null ? views : known.views(),
                        System.currentTimeMillis() + (found ? FRESH_MS : MISSING_MS)));
                loading.remove(key);
                started.done().complete(null);
            }
        });
    }

    private SkinViews fromLibrary(String player) {
        refresh(player);
        String key = player.toLowerCase(Locale.ROOT);
        Loading pending = loading.get(key);
        // 有旧的先用旧的；没有才等，而且从开始取的那一刻算起，多个玩家不会累加
        if (pending != null && !library.containsKey(key)) {
            try {
                pending.done().get(Math.max(0, pending.startedAt() + WAIT_MS - System.currentTimeMillis()),
                        java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException slow) {
                // 这次先不显示
            }
        }
        Loaded loaded = library.get(key);
        return loaded == null ? SkinViews.EMPTY : loaded.views();
    }

    private SkinViews lookup(String server, String player) {
        SkinViews reported = reported(server, player);
        return reported != SkinViews.EMPTY || player == null ? reported : fromLibrary(player);
    }

    private synchronized SkinViews reported(String server, String player) {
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
