package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * 定时群消息（对应 DBot 的「定时任务」）。
 *
 * <p>每条任务是一条五段式 cron + 目标连接/群 + 文本。调度线程每 20 秒检查一次，
 * 以「分钟」为单位去重：同一分钟只发一次，重启后靠持久化的 {@code lastMinute} 避免补发或重发。
 * 文本支持 {@code #date}、{@code #time}、{@code #weekday}、{@code #group} 占位符。</p>
 */
public class ScheduledMessageService {
    static final String COLLECTION = "qqrobot-schedule";
    private static final int MAX_TASKS = 200;
    private static final int MAX_TEXT = 2000;
    private static final String DEFAULT_ZONE = "Asia/Shanghai";
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");
    private static final String[] WEEKDAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    /** 发送端口：(connectionId|groupId, text) → 是否送达。由 {@link GroupService} 提供。 */
    public interface Sender {
        CompletableFuture<Boolean> send(String connectionId, String groupId, String text);
    }

    private final PluginDocumentStore documents;
    private final Sender sender;
    private final Clock clock;
    private final BiFunction<String, String, String> groupName;
    private ScheduledExecutorService timer;

    public ScheduledMessageService(PluginDocumentStore documents, Sender sender, Clock clock,
                                   BiFunction<String, String, String> groupName) {
        this.documents = documents;
        this.sender = sender;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.groupName = groupName == null ? (connection, group) -> group : groupName;
    }

    public synchronized void start() {
        if (timer != null) {
            return;
        }
        timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "qqrobot-schedule");
            thread.setDaemon(true);
            return thread;
        });
        timer.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (RuntimeException exception) {
                System.getLogger("qqrobot").log(System.Logger.Level.WARNING, "定时群消息检查失败: " + exception);
            }
        }, 5, 20, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        if (timer != null) {
            timer.shutdownNow();
            timer = null;
        }
    }

    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> document : documents.findAll(COLLECTION, 1, MAX_TASKS)) {
            rows.add(view(document));
        }
        rows.sort(Comparator.comparing(row -> String.valueOf(row.getOrDefault("name", ""))));
        return rows;
    }

    public Map<String, Object> save(Map<String, Object> input) {
        Map<String, Object> task = normalize(input);
        String id = text(task.get("id"));
        if (id.isBlank()) {
            if (documents.findAll(COLLECTION, 1, MAX_TASKS + 1).size() >= MAX_TASKS) {
                throw QqRobotException.badRequest("定时任务最多 " + MAX_TASKS + " 条");
            }
            id = UUID.randomUUID().toString();
            task.put("id", id);
        } else {
            Map<String, Object> existing = documents.findById(COLLECTION, id)
                    .orElseThrow(() -> QqRobotException.notFound("定时任务不存在"));
            // 运行状态由调度线程维护，编辑表单不能把它覆盖掉。
            task.put("lastMinute", text(existing.get("lastMinute")));
            task.put("lastRunAt", text(existing.get("lastRunAt")));
            task.put("lastResult", text(existing.get("lastResult")));
        }
        documents.save(COLLECTION, id, task);
        return view(task);
    }

    public void delete(String id) {
        documents.delete(COLLECTION, id);
    }

    /** 立即发送一次，用于后台「试发」。不改变计划触发的分钟去重。 */
    public CompletableFuture<Boolean> runNow(String id) {
        Map<String, Object> task = documents.findById(COLLECTION, id)
                .orElseThrow(() -> QqRobotException.notFound("定时任务不存在"));
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone(text(task.get("timezone"))));
        return deliver(task, now, false);
    }

    /** 检查一次所有任务；包可见便于单测驱动时钟。 */
    void tick() {
        for (Map<String, Object> task : documents.findAll(COLLECTION, 1, MAX_TASKS)) {
            if (!Boolean.TRUE.equals(task.get("enabled"))) {
                continue;
            }
            CronExpression cron;
            ZonedDateTime now;
            try {
                cron = CronExpression.parse(text(task.get("cron")));
                now = ZonedDateTime.now(clock).withZoneSameInstant(zone(text(task.get("timezone"))))
                        .truncatedTo(ChronoUnit.MINUTES);
            } catch (RuntimeException exception) {
                continue;
            }
            String minute = MINUTE.format(now);
            if (!cron.matches(now) || minute.equals(text(task.get("lastMinute")))) {
                continue;
            }
            // 先落库本分钟，再发送：发送失败也不在同一分钟重试刷屏。
            task.put("lastMinute", minute);
            documents.save(COLLECTION, text(task.get("id")), task);
            deliver(task, now, true);
        }
    }

    private CompletableFuture<Boolean> deliver(Map<String, Object> task, ZonedDateTime now, boolean scheduled) {
        String connection = text(task.get("connectionId"));
        String group = text(task.get("groupId"));
        String body = render(text(task.get("message")), now, groupName.apply(connection, group));
        CompletableFuture<Boolean> result;
        try {
            result = sender.send(connection, group, body);
        } catch (RuntimeException exception) {
            result = CompletableFuture.completedFuture(false);
        }
        return result.exceptionally(error -> false).thenApply(ok -> {
            String id = text(task.get("id"));
            documents.findById(COLLECTION, id).ifPresent(current -> {
                Map<String, Object> updated = new LinkedHashMap<>(current);
                updated.put("lastRunAt", clock.instant().toString());
                updated.put("lastResult", (scheduled ? "定时" : "试发") + (ok ? "成功" : "失败"));
                documents.save(COLLECTION, id, updated);
            });
            return ok;
        });
    }

    static String render(String template, ZonedDateTime now, String group) {
        return template
                .replace("#date", now.toLocalDate().toString())
                .replace("#time", String.format("%02d:%02d", now.getHour(), now.getMinute()))
                .replace("#weekday", WEEKDAYS[now.getDayOfWeek().getValue() - 1])
                .replace("#group", group == null ? "" : group);
    }

    private Map<String, Object> normalize(Map<String, Object> input) {
        if (input == null) {
            throw QqRobotException.badRequest("请求体不能为空");
        }
        String name = text(input.get("name")).strip();
        String cron = text(input.get("cron")).strip();
        String zone = text(input.get("timezone")).strip();
        String connection = text(input.get("connectionId")).strip();
        String group = text(input.get("groupId")).strip();
        String message = text(input.get("message")).strip();
        boolean enabled = Boolean.TRUE.equals(input.get("enabled"))
                || "true".equalsIgnoreCase(text(input.get("enabled")));
        if (name.isBlank() || name.length() > 60) {
            throw QqRobotException.badRequest("请填写任务名称（最多 60 字）");
        }
        CronExpression.parse(cron);
        zone(zone.isBlank() ? DEFAULT_ZONE : zone);
        if (enabled && (connection.isBlank() || group.isBlank() || message.isBlank())) {
            throw QqRobotException.badRequest("启用任务前请选择机器人连接、群并填写消息");
        }
        if (message.length() > MAX_TEXT) {
            throw QqRobotException.badRequest("消息最多 " + MAX_TEXT + " 字");
        }
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", text(input.get("id")).strip());
        task.put("name", name);
        task.put("enabled", enabled);
        task.put("cron", CronExpression.parse(cron).source());
        task.put("timezone", zone.isBlank() ? DEFAULT_ZONE : zone);
        task.put("connectionId", connection);
        task.put("groupId", group);
        task.put("message", message);
        task.put("lastMinute", "");
        task.put("lastRunAt", "");
        task.put("lastResult", "");
        return task;
    }

    private Map<String, Object> view(Map<String, Object> task) {
        Map<String, Object> row = new LinkedHashMap<>(task);
        row.remove("lastMinute");
        String next = "";
        try {
            ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(zone(text(task.get("timezone"))));
            ZonedDateTime at = CronExpression.parse(text(task.get("cron"))).next(now);
            next = at == null ? "" : at.toOffsetDateTime().toString();
        } catch (RuntimeException ignored) {
            // 旧数据损坏时只是不显示下次时间。
        }
        row.put("nextRunAt", Boolean.TRUE.equals(task.get("enabled")) ? next : "");
        return row;
    }

    private static ZoneId zone(String value) {
        try {
            return ZoneId.of(value == null || value.isBlank() ? DEFAULT_ZONE : value);
        } catch (DateTimeException exception) {
            throw QqRobotException.badRequest("无效时区：" + value);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
