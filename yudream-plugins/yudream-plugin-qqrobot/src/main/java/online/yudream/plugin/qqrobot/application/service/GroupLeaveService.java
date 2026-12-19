package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.plugin.qqrobot.domain.BindSettings;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 退群后的等待（进服资格与在线踢出在退群当时就生效，见 {@link QqBotService}）：记录落库，10 分钟内重新入群或在群里发言就取消，到期后按设置「只通知」或「停用游戏登录」。
 *
 * <p>后端停机期间收不到「重新入群」，所以停机时已到期的记录在启动后再等一个完整的 10 分钟，不会一启动就停用。</p>
 */
public final class GroupLeaveService {
    static final String COLLECTION = "qqrobot-leave";
    static final long WAIT = 10 * 60_000L;
    private static final long RETRY = 60_000L;
    private static final int MAX_ATTEMPTS = 3;
    private static final long KEEP = 30L * 24 * 3600_000L;
    private static final String WAITING = "waiting";

    /** 到期处理：返回结果状态；账号或角色暂时查不到时抛异常，由本类重试。 */
    public interface Settler {
        Outcome settle(PluginMessagingIdentity identity, String who, String mode);
        /** 等待期间每轮检查一次：退群当时没踢到的（桥接断线、刚进服）补踢。 */
        default void stillWaiting(PluginMessagingIdentity identity) { }
        /** 重试仍失败，没有停用任何人。 */
        void gaveUp(String who);
    }

    /** state：locked 已停用 / partial 部分失败 / notified 只通知 / unlinked 未关联官网账号 / other-group 仍在其他群。 */
    public record Outcome(String state, List<String> players) { }

    private final PluginDocumentStore documents;
    private final SettingsService settings;
    private final Settler settler;
    private final Clock clock;
    private ScheduledExecutorService timer;
    private long purgedAt;
    private Runnable extra = () -> { };

    public GroupLeaveService(PluginDocumentStore documents, SettingsService settings, Settler settler, Clock clock) {
        this.documents = documents;
        this.settings = settings;
        this.settler = settler;
        this.clock = clock;
    }

    /** 与退群检查同一个定时器上的附带工作（新关联到期写入宿主）。 */
    public void alsoRun(Runnable extra) {
        this.extra = extra;
    }

    public synchronized void start() {
        if (timer != null) return;
        resume();
        timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "qqrobot-group-leave");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleWithFixedDelay(() -> {
            try {
                tick();
                extra.run();
            } catch (RuntimeException | LinkageError error) {
                log("退群等待检查失败: " + error);
            }
        }, 15, 15, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    /** 启动时：停机期间已到期的重新等 10 分钟，未到期的按原时间继续。 */
    synchronized void resume() {
        long now = clock.millis();
        for (var row : waiting()) {
            if (QqLinkService.number(row.get("dueAt")) <= now) update(row, Map.of("dueAt", now + WAIT));
        }
    }

    /** 记录一次退群；同一事件重复投递、或已在等待中的不重新计时。 */
    public synchronized void begin(PluginMessagingIdentity identity, String who, long leftAt) {
        String key = QqLinkService.key(identity);
        String id = key + "-" + leftAt;
        if (documents.findById(COLLECTION, id).isPresent() || waiting(key) != null) return;
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("key", key);
        row.put("state", WAITING);
        row.put("who", who);
        row.put("leftAt", leftAt);
        row.put("createdAt", clock.millis());
        row.put("dueAt", clock.millis() + WAIT);
        row.put("attempts", 0);
        row.put("protocol", identity.protocol());
        row.put("identityType", text(identity.identityType()));
        row.put("identity", identity.identity());
        row.put("appId", text(identity.appId()));
        row.put("groupOpenid", text(identity.groupOpenid()));
        row.put("connectionId", text(identity.connectionId()));
        documents.save(COLLECTION, id, row);
    }

    /** 重新入群或在群里发言：取消等待。早于退群时间的迟到消息不算。 */
    public void returned(PluginMessagingIdentity identity, long at, String reason) {
        String key = QqLinkService.key(identity);
        if (waiting(key) == null) return;
        synchronized (this) {
            var row = waiting(key);
            if (row == null || at < QqLinkService.number(row.get("leftAt"))) return;
            update(row, Map.of("state", "cancelled", "reason", reason, "settledAt", clock.millis()));
        }
    }

    synchronized void tick() {
        long now = clock.millis();
        for (var row : waiting()) {
            if (QqLinkService.number(row.get("dueAt")) <= now) settle(row, now);
            else settler.stillWaiting(identity(row));
        }
        if (now - purgedAt > 24 * 3600_000L) {
            purgedAt = now;
            for (var row : documents.findAll(COLLECTION, 1, 1000)) {
                if (!WAITING.equals(row.get("state")) && QqLinkService.number(row.get("createdAt")) < now - KEEP) {
                    documents.delete(COLLECTION, String.valueOf(row.get("id")));
                }
            }
        }
    }

    private void settle(Map<String, Object> row, long now) {
        String mode = settings.bindSettings().groupLeaveMode();
        String group = String.valueOf(row.get("groupOpenid"));
        if (BindSettings.LEAVE_OFF.equals(mode) || settings.configuredGroup(group).filter(value -> value.enabled()).isEmpty()) {
            update(row, Map.of("state", "cancelled", "reason", "disabled", "settledAt", now));
            return;
        }
        var identity = identity(row);
        String who = String.valueOf(row.get("who"));
        try {
            Outcome outcome = settler.settle(identity, who, mode);
            update(row, Map.of("state", outcome.state(), "mode", mode, "players", outcome.players(), "settledAt", now));
        } catch (RuntimeException | LinkageError error) {
            int attempts = (int) QqLinkService.number(row.get("attempts")) + 1;
            log("退群处理未完成（第 " + attempts + " 次）: " + error);
            if (attempts < MAX_ATTEMPTS) {
                update(row, Map.of("attempts", attempts, "dueAt", now + RETRY));
            } else {
                update(row, Map.of("state", "failed", "mode", mode, "attempts", attempts, "settledAt", now));
                settler.gaveUp(who);
            }
        }
    }

    /** 管理后台：近 30 天的退群处理记录，成员标识已打码。 */
    public List<Map<String, Object>> recent() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var row : documents.findAll(COLLECTION, 1, 1000)) {
            Map<String, Object> view = new LinkedHashMap<>();
            for (String key : List.of("id", "state", "reason", "mode", "who", "players")) {
                if (row.get(key) != null) view.put(key, row.get(key));
            }
            for (String key : List.of("leftAt", "dueAt", "settledAt")) {
                long value = QqLinkService.number(row.get(key));
                if (value > 0) view.put(key, Instant.ofEpochMilli(value).toString());
            }
            result.add(view);
        }
        result.sort(Comparator.comparing((Map<String, Object> row) -> String.valueOf(row.get("leftAt"))).reversed());
        return result.size() > 200 ? List.copyOf(result.subList(0, 200)) : result;
    }

    private List<Map<String, Object>> waiting() {
        return List.copyOf(documents.findByField(COLLECTION, "state", WAITING, 1, 1000));
    }

    private Map<String, Object> waiting(String key) {
        return documents.findByField(COLLECTION, "key", key, 1, 100).stream()
                .filter(row -> WAITING.equals(row.get("state"))).findFirst().orElse(null);
    }

    private void update(Map<String, Object> row, Map<String, Object> change) {
        Map<String, Object> next = new LinkedHashMap<>(row);
        next.putAll(change);
        documents.save(COLLECTION, String.valueOf(row.get("id")), next);
    }

    private static PluginMessagingIdentity identity(Map<String, Object> row) {
        return new PluginMessagingIdentity(String.valueOf(row.get("protocol")), String.valueOf(row.get("identityType")),
                String.valueOf(row.get("identity")), blank(row.get("appId")), String.valueOf(row.get("groupOpenid")), blank(row.get("connectionId")));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String blank(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value);
    }

    private static void log(String message) {
        System.getLogger("qqrobot").log(System.Logger.Level.WARNING, message);
    }
}
