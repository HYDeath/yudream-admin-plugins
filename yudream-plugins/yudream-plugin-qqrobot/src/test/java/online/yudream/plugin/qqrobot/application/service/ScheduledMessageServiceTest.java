package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduledMessageServiceTest {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void cronSupportsListsRangesStepsAndSundaySeven() {
        CronExpression cron = CronExpression.parse("*/15 8-10 * * 1-5");
        assertTrue(cron.matches(ZonedDateTime.of(2026, 12, 4, 9, 30, 0, 0, SHANGHAI))); // Friday
        assertFalse(cron.matches(ZonedDateTime.of(2026, 12, 5, 9, 30, 0, 0, SHANGHAI))); // Saturday
        assertFalse(cron.matches(ZonedDateTime.of(2026, 12, 4, 9, 31, 0, 0, SHANGHAI)));
        assertTrue(CronExpression.parse("0 0 * * 7").matches(ZonedDateTime.of(2026, 12, 6, 0, 0, 0, 0, SHANGHAI)));
        assertTrue(CronExpression.parse("@daily").matches(ZonedDateTime.of(2026, 12, 6, 0, 0, 0, 0, SHANGHAI)));
        // 日与周同时限定时取并集（crontab 语义）。
        CronExpression either = CronExpression.parse("0 12 1 * 1");
        assertTrue(either.matches(ZonedDateTime.of(2026, 12, 7, 12, 0, 0, 0, SHANGHAI))); // Monday
        assertTrue(either.matches(ZonedDateTime.of(2027, 1, 1, 12, 0, 0, 0, SHANGHAI)));  // 1st, Friday
        assertEquals(ZonedDateTime.of(2026, 12, 4, 20, 0, 0, 0, SHANGHAI),
                CronExpression.parse("0 20 * * *").next(ZonedDateTime.of(2026, 12, 4, 19, 59, 30, 0, SHANGHAI)));
    }

    @Test
    void cronRejectsMalformedFields() {
        assertThrows(QqRobotException.class, () -> CronExpression.parse("0 20 * *"));
        assertThrows(QqRobotException.class, () -> CronExpression.parse("60 * * * *"));
        assertThrows(QqRobotException.class, () -> CronExpression.parse("0 5-2 * * *"));
        assertThrows(QqRobotException.class, () -> CronExpression.parse("0 */0 * * *"));
        assertThrows(QqRobotException.class, () -> CronExpression.parse("a * * * *"));
    }

    @Test
    void firesOncePerMatchingMinuteAndRendersPlaceholders() {
        Documents documents = new Documents();
        List<String> sent = new ArrayList<>();
        MutableClock clock = new MutableClock(ZonedDateTime.of(2026, 12, 4, 19, 59, 50, 0, SHANGHAI).toInstant());
        ScheduledMessageService service = new ScheduledMessageService(documents,
                (connection, group, text) -> {
                    sent.add(connection + "|" + group + "|" + text);
                    return CompletableFuture.completedFuture(true);
                }, clock, (connection, group) -> "测试群");
        Map<String, Object> saved = service.save(Map.of("name", "晚间公告", "enabled", true, "cron", "0 20 * * *",
                "connectionId", "c1", "groupId", "g1", "message", "#group #date #weekday #time 开服啦"));
        assertEquals("Asia/Shanghai", saved.get("timezone"));
        assertTrue(String.valueOf(saved.get("nextRunAt")).startsWith("2026-12-04T20:00"));

        service.tick();
        assertTrue(sent.isEmpty());
        clock.now = ZonedDateTime.of(2026, 12, 4, 20, 0, 5, 0, SHANGHAI).toInstant();
        service.tick();
        clock.now = ZonedDateTime.of(2026, 12, 4, 20, 0, 45, 0, SHANGHAI).toInstant();
        service.tick();
        assertEquals(List.of("c1|g1|测试群 2026-12-04 周五 20:00 开服啦"), sent);
        Map<String, Object> row = service.list().getFirst();
        assertEquals("定时成功", row.get("lastResult"));
        assertFalse(row.containsKey("lastMinute"));

        // 编辑任务不能清掉本分钟的去重标记，否则保存后会立即重发。
        Map<String, Object> edit = new LinkedHashMap<>(row);
        edit.put("message", "改过的公告");
        service.save(edit);
        service.tick();
        assertEquals(1, sent.size());

        clock.now = ZonedDateTime.of(2026, 12, 5, 20, 0, 1, 0, SHANGHAI).toInstant();
        service.tick();
        assertEquals(2, sent.size());
    }

    @Test
    void disabledTasksDoNotFireAndEnabledTasksNeedTarget() {
        Documents documents = new Documents();
        List<String> sent = new ArrayList<>();
        MutableClock clock = new MutableClock(ZonedDateTime.of(2026, 12, 4, 20, 0, 0, 0, SHANGHAI).toInstant());
        ScheduledMessageService service = new ScheduledMessageService(documents,
                (c, g, t) -> { sent.add(t); return CompletableFuture.completedFuture(true); }, clock, null);
        assertThrows(QqRobotException.class, () -> service.save(Map.of("name", "x", "enabled", true,
                "cron", "* * * * *", "message", "hi")));
        assertThrows(QqRobotException.class, () -> service.save(Map.of("name", "x", "enabled", false,
                "cron", "* * * * *", "timezone", "Mars/Base")));
        service.save(Map.of("name", "草稿", "enabled", false, "cron", "* * * * *"));
        service.tick();
        assertTrue(sent.isEmpty());
    }

    @Test
    void runNowReportsFailureWithoutBlockingSchedule() {
        Documents documents = new Documents();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T12:00:00Z"));
        ScheduledMessageService service = new ScheduledMessageService(documents,
                (c, g, t) -> CompletableFuture.failedFuture(new IllegalStateException("offline")), clock, null);
        String id = String.valueOf(service.save(Map.of("name", "试发", "enabled", true, "cron", "0 0 * * *",
                "connectionId", "c", "groupId", "g", "message", "hello")).get("id"));
        assertFalse(service.runNow(id).join());
        assertEquals("试发失败", service.list().getFirst().get("lastResult"));
        assertThrows(QqRobotException.class, () -> service.runNow("missing"));
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final class Documents implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new LinkedHashMap<>();

        @Override
        public Map<String, Object> save(String collection, String id, Map<String, Object> document) {
            Map<String, Object> stored = new LinkedHashMap<>(document);
            stored.put("id", id);
            values.put(collection + "/" + id, stored);
            return stored;
        }

        @Override
        public Optional<Map<String, Object>> findById(String collection, String id) {
            return Optional.ofNullable(values.get(collection + "/" + id)).map(LinkedHashMap::new);
        }

        @Override
        public List<Map<String, Object>> findAll(String collection, int page, int size) {
            return values.entrySet().stream().filter(entry -> entry.getKey().startsWith(collection + "/"))
                    .map(entry -> (Map<String, Object>) new LinkedHashMap<>(entry.getValue()))
                    .skip((long) (page - 1) * size).limit(size).toList();
        }

        @Override
        public List<Map<String, Object>> findByField(String collection, String field, Object value, int page, int size) {
            return findAll(collection, page, size).stream()
                    .filter(document -> java.util.Objects.equals(document.get(field), value)).toList();
        }

        @Override
        public long count(String collection) {
            return findAll(collection, 1, Integer.MAX_VALUE).size();
        }

        @Override
        public void delete(String collection, String id) {
            values.remove(collection + "/" + id);
        }
    }
}
