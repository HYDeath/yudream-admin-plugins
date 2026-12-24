package online.yudream.base.plugin.invitation;

import online.yudream.base.plugin.invitation.api.InvitationApi;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 全部从 HTTP 端点进入：插件按真实 onEnable 装配，只替换宿主存储、用户与依赖插件。 */
class InvitationHttpTest {
    private static final long DAY = 86_400_000L;
    private static final long HOUR = 3_600_000L;
    private final FakeHost host = new FakeHost();
    private final FakeHost.Site site = host.start();

    // ---- 邀请码：生成、自定义、唯一 ----

    @Test
    void 已开通主号自动获得邀请码且反复读取不变() {
        host.player(1, "Alice");
        String code = text(site.get(1, "/me/invitation"), "code");
        assertTrue(code.matches("[A-Z2-9]{8}"), code);
        assertEquals(code, text(site.get(1, "/me/invitation"), "code"));
    }

    @Test
    void 未开通游戏账号没有邀请码() {
        host.user(1, "Alice");
        var mine = site.get(1, "/me/invitation");
        assertEquals(200, mine.status());
        assertEquals(false, mine.data().get("eligible"));
        assertNull(mine.data().get("code"));
        assertEquals(403, site.put(1, "/me/code", "Alice88").status());
    }

    @Test
    void 自定义邀请码支持中英数并校验长度字符() {
        host.player(1, "Alice");
        for (String bad : List.of("", "abc", "abcdefghijk", "ab_cd", "ab cd", "表情😀😀", "ab<b>"))
            assertEquals(400, site.put(1, "/me/code", bad).status(), bad);
        assertEquals(200, site.put(1, "/me/code", "星海Abc7").status());
        assertEquals("星海Abc7", text(site.get(1, "/me/invitation"), "code"));
    }

    @Test
    void 大小写与全角视为同一个码() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.user(3, "Carol");
        assertEquals(200, site.put(1, "/me/code", "StarSea").status());
        assertEquals(409, site.put(2, "/me/code", "starsea").status());
        assertEquals(409, site.put(2, "/me/code", "ＳＴＡＲＳＥＡ").status());
        assertEquals("Alice", text(site.lookup(3, " ｓｔａｒsea "), "inviterName"));
    }

    @Test
    void 保留词冒充词和不雅词被拒绝() {
        int user = 0;
        for (String bad : List.of("admin88", "Adm1n", "官方客服", "服主本人", "管理员001", "gm001", "璇玑之境", "fuck123", "傻逼玩家", "YuDream1")) {
            host.player(++user, "Player" + user);
            assertEquals(400, site.put(user, "/me/code", bad).status(), bad);
        }
        for (String good : List.of("model", "shopkeeper", "星海云梦", "gmark")) {
            host.player(++user, "Player" + user);
            assertEquals(200, site.put(user, "/me/code", good).status(), good);
        }
    }

    @Test
    void 不能使用其他玩家的游戏ID但可以用自己的() {
        host.player(1, "Alice");
        host.player(2, "BobCraft");
        assertEquals(409, site.put(1, "/me/code", "bobcraft").status());
        assertEquals(200, site.put(1, "/me/code", "Alice").status());
    }

    @Test
    void 修改后冷却三十天旧码保留三十天后释放() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.user(3, "Carol");
        assertEquals(200, site.put(1, "/me/code", "first1").status());
        assertEquals(409, site.put(1, "/me/code", "second2").status(), "冷却中");
        host.age("invitation_players", "1", 31 * DAY);
        assertEquals(200, site.put(1, "/me/code", "second2").status());
        assertEquals("Alice", text(site.lookup(3, "FIRST1"), "inviterName"), "旧码在保留期内仍可用");
        assertEquals(409, site.put(2, "/me/code", "first1").status(), "保留期内别人不能占用");
        host.age("invitation_players", "1", 31 * DAY);
        assertEquals(404, site.lookup(3, "first1").status(), "过期旧码失效");
        assertEquals(200, site.put(2, "/me/code", "first1").status(), "释放后可被使用");
        assertEquals("Bob", text(site.lookup(3, "first1"), "inviterName"));
        assertEquals("Alice", text(site.lookup(3, "second2"), "inviterName"));
    }

    @Test
    void 只改大小写不占用冷却且相同内容无变化() {
        host.player(1, "Alice");
        site.put(1, "/me/code", "starsea");
        assertEquals(200, site.put(1, "/me/code", "starsea").status());
        assertEquals(200, site.put(1, "/me/code", "StarSea").status());
        assertEquals("StarSea", text(site.get(1, "/me/invitation"), "code"));
    }

    @Test
    void 并发抢同一个码只有一人成功_含热重载时的两个插件实例() throws Exception {
        for (int i = 1; i <= 24; i++) host.player(i, "Player" + i);
        FakeHost.Site second = host.start();
        List<Integer> statuses = race(24, i -> (i % 2 == 0 ? site : second).put(i, "/me/code", i % 3 == 0 ? "GOLDEN" : "golden").status());
        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), statuses.toString());
        assertEquals(23, statuses.stream().filter(s -> s == 409).count(), statuses.toString());
    }

    @Test
    void 并发首次读取只生成一个码() throws Exception {
        host.player(1, "Alice");
        FakeHost.Site second = host.start();
        List<String> codes = race(16, i -> text((i % 2 == 0 ? site : second).get(1, "/me/invitation"), "code"));
        assertEquals(1, Set.copyOf(codes).size(), codes.toString());
    }

    // ---- 查询 ----

    @Test
    void 查询只返回邀请人游戏ID() {
        host.player(1, "Alice");
        host.user(2, "Bob");
        site.put(1, "/me/code", "starsea");
        assertEquals(Map.of("inviterName", "Alice"), site.lookup(2, "starsea").data());
        assertEquals(404, site.lookup(2, "nobody9").status());
        assertEquals(409, site.lookup(1, "starsea").status(), "自己的码");
        assertEquals(401, site.lookup(null, "starsea").status());
    }

    @Test
    void 查询限流() {
        host.player(1, "Alice");
        host.user(2, "Bob");
        host.user(3, "Carol");
        site.put(1, "/me/code", "starsea");
        for (int i = 0; i < 10; i++) assertEquals(404, site.lookup(2, "nobody" + i).status());
        assertEquals(429, site.lookup(2, "starsea").status());
        assertEquals(429, site.bind(2, "starsea").status(), "绑定与查询共用额度，不能借绑定继续猜码");
        assertEquals(200, site.lookup(3, "starsea").status(), "不影响其他人");
    }

    @Test
    void 同一地址换账号猜码也会限流() {
        for (int user = 1; user <= 40; user++) host.user(user, "Player" + user);
        for (int i = 0; i < 30; i++) assertEquals(404, site.lookupFrom("203.0.113.9", i + 1, "nobody" + i).status());
        assertEquals(429, site.lookupFrom("203.0.113.9", 31, "nobody").status());
        assertEquals(404, site.lookupFrom("203.0.113.10", 32, "nobody").status());
    }

    @Test
    void 版本号在三处一致() throws Exception {
        String version = online.yudream.base.plugin.invitation.bootstrap.InvitationPlugin.VERSION;
        try (var yml = getClass().getResourceAsStream("/plugin.yml"); var store = getClass().getResourceAsStream("/store.json")) {
            assertTrue(new String(yml.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains("version: " + version + "\n"));
            assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().readTree(store).path("releaseNotes").asText().startsWith(version + "："));
        }
        assertTrue(java.nio.file.Files.readString(java.nio.file.Path.of("pom.xml")).contains("<version>" + version + "</version>"));
    }

    // ---- 绑定 ----

    @Test
    void 被邀请人填码后永久锁定一个邀请人() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.user(3, "Carol");
        site.put(1, "/me/code", "alicecode");
        site.put(2, "/me/code", "bobcode");
        var bound = site.bind(3, "AliceCode");
        assertEquals(200, bound.status());
        assertEquals("Alice", text(bound, "inviterName"));
        assertEquals(200, site.bind(3, "alicecode").status(), "重复提交同一邀请人是幂等的");
        assertEquals(409, site.bind(3, "bobcode").status());
        assertEquals("Alice", ((Map<?, ?>) site.get(3, "/me/invitation").data().get("inviter")).get("name"));
        assertEquals(1, site.get(1, "/me/summary").data().get("boundCount"));
        assertEquals(0, site.get(2, "/me/summary").data().get("boundCount"));
        assertEquals(1, host.rows("invitation_relations").size());
    }

    @Test
    void 并发填不同的码只留下一个邀请人() throws Exception {
        for (int i = 1; i <= 8; i++) {
            host.player(i, "Player" + i);
            site.put(i, "/me/code", "code" + i);
        }
        host.user(99, "Newbie");
        FakeHost.Site second = host.start();
        List<Integer> statuses = race(8, i -> (i % 2 == 0 ? site : second).bind(99, "code" + i).status());
        assertEquals(1, statuses.stream().filter(s -> s == 200).count(), statuses.toString());
        assertEquals(1, host.rows("invitation_relations").size());
    }

    @Test
    void 不能自邀也不能互邀或成环() throws Exception {
        for (int i = 1; i <= 3; i++) {
            host.player(i, "Player" + i);
            site.put(i, "/me/code", "code" + i);
        }
        assertEquals(409, site.bind(1, "code1").status());
        assertEquals(200, site.bind(2, "code1").status());
        assertEquals(409, site.bind(1, "code2").status(), "互邀");
        assertEquals(200, site.bind(3, "code2").status());
        assertEquals(409, site.bind(1, "code3").status(), "三人成环");
    }

    @Test
    void 并发互邀只有一条成立() throws Exception {
        for (int round = 0; round < 10; round++) {
            FakeHost h = new FakeHost();
            FakeHost.Site s = h.start();
            h.player(1, "Alice");
            h.player(2, "Bob");
            s.put(1, "/me/code", "alicecode");
            s.put(2, "/me/code", "bobcode");
            race(2, i -> s.bind(i, i == 1 ? "bobcode" : "alicecode").status());
            assertEquals(1, h.rows("invitation_relations").size());
        }
    }

    @Test
    void 风控阻止和停用账号不能绑定() {
        host.player(1, "Alice");
        host.user(2, "Bob");
        site.put(1, "/me/code", "alicecode");
        host.risk.put("2", "BLOCKED");
        assertEquals(409, site.bind(2, "alicecode").status());
        host.risk.clear();
        host.status(1, "DISABLED");
        assertEquals(404, site.bind(2, "alicecode").status(), "邀请人停用后码失效");
        assertEquals(0, host.rows("invitation_relations").size());
    }

    @Test
    void 旧的按UID认领入口已关闭() {
        host.player(1, "Alice");
        host.user(2, "Bob");
        var response = site.post(1, "/me/bind", Map.of("inviteeUserId", "2"));
        assertEquals(410, response.status());
        assertTrue(String.valueOf(response.body().get("message")).contains("邀请码"));
        assertEquals(0, host.rows("invitation_relations").size());
        for (var method : InvitationApi.class.getMethods())
            assertNotEquals("bind", method.getName(), "插件间接口也不能按 UID 认领");
    }

    // ---- 名单、已有数据与奖励 ----

    @Test
    void 邀请人能看到已加入名单() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.user(3, "Carol");
        site.put(1, "/me/code", "alicecode");
        site.bind(2, "alicecode");
        site.bind(3, "alicecode");
        var data = site.get(1, "/me/invitation").data();
        assertEquals(2, data.get("invitedTotal"));
        List<?> list = (List<?>) data.get("invited");
        assertEquals(Set.of("Bob", "Carol"), list.stream().map(r -> ((Map<?, ?>) r).get("name")).collect(Collectors.toSet()));
        for (Object row : list) {
            assertFalse(((Map<?, ?>) row).containsKey("inviteeUserId"));
            assertEquals("Bob".equals(((Map<?, ?>) row).get("name")), ((Map<?, ?>) row).get("joined"));
        }
    }

    @Test
    void 已有重复关系只报告不删除() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.player(4, "Dave");
        host.user(3, "Carol");
        host.legacy("1", "3", 100, "PENDING");
        host.legacy("2", "3", 50, "PENDING");
        host.legacy("1", "4", 10, "PENDING");
        var report = site.get(9, "/admin/duplicates").data();
        assertEquals(1, report.get("total"));
        Map<?, ?> row = (Map<?, ?>) ((List<?>) report.get("records")).getFirst();
        assertEquals("3", row.get("inviteeUserId"));
        assertEquals("2", row.get("effectiveInviterUserId"), "最早的一条生效");
        assertEquals(3, host.rows("invitation_relations").size());
        site.put(4, "/me/code", "davecode");
        assertEquals(409, site.bind(3, "davecode").status(), "已有关系同样视为锁定");
    }

    private void invited() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        site.put(1, "/me/code", "alicecode");
        assertEquals(200, site.bind(2, "alicecode").status());
    }

    private InvitationApi.Relation relation() { return site.api().relations("1").getFirst(); }

    @Test
    void 只计算填码之后的在线时长() {
        invited();
        site.report(2, 500 * HOUR);
        assertEquals(0, relation().playMs(), "填码之前玩的不算");
        site.report(2, 500 * HOUR + DAY - 1);
        assertFalse(relation().qualified());
        assertTrue(site.api().recentlyQualified(0).isEmpty());
        site.report(2, 500 * HOUR + DAY);
        assertTrue(relation().qualified());
        assertEquals(DAY, relation().playMs());
        assertEquals("Bob", relation().inviteeName());
        assertEquals(List.of("1"), site.api().recentlyQualified(0));
        assertEquals(1, site.get(1, "/me/summary").data().get("qualifiedCount"));
        long at = relation().qualifiedAt();
        site.report(2, 900 * HOUR);
        assertEquals(DAY, relation().playMs(), "达标后不再累计");
        assertEquals(at, relation().qualifiedAt());
        assertTrue(site.api().recentlyQualified(System.currentTimeMillis() + 1000).isEmpty(), "过期的不再提醒");
    }

    @Test
    void 各服各角色分开累计且统计清零不倒扣() {
        invited();
        site.api().reportOnline("2", "s1", HOUR);
        site.api().reportOnline("2", "s2", 90 * HOUR);
        site.api().reportOnline("2", "s1", 3 * HOUR);
        site.api().reportOnline("2", "s2", 91 * HOUR);
        assertEquals(3 * HOUR, relation().playMs());
        site.api().reportOnline("2", "s1", 0);
        assertEquals(3 * HOUR, relation().playMs());
        site.api().reportOnline("2", "s1", HOUR);
        assertEquals(4 * HOUR, relation().playMs());
    }

    @Test
    void 没有邀请人的玩家上报时不写任何数据() {
        host.player(3, "Carol");
        site.report(3, HOUR);
        site.report(3, 99 * HOUR);
        assertTrue(host.rows("invitation_relations").isEmpty());
        assertThrows(RuntimeException.class, () -> site.api().reportOnline("3", "坏来源", 1));
        assertThrows(RuntimeException.class, () -> site.api().reportOnline("3", "s1", -1));
    }

    @Test
    void 重复关系只算生效的邀请人() {
        host.player(1, "Alice");
        host.player(2, "Bob");
        host.legacy("1", "3", 100, "PENDING");
        host.legacy("2", "3", 50, "PENDING");
        site.report(3, 0);
        site.report(3, DAY);
        assertEquals(List.of("2"), site.api().recentlyQualified(0));
        assertTrue(site.api().relations("1").isEmpty());
        assertTrue(site.api().relations("2").getFirst().legacy(), "旧站的关系要标明，奖励插件据此不再重发");
    }

    @Test
    void 并发上报不会多算时长() throws Exception {
        invited();
        site.report(2, 0);
        FakeHost.Site second = host.start();
        race(16, i -> { (i % 2 == 0 ? site : second).report(2, 5 * HOUR); return 0; });
        assertEquals(5 * HOUR, relation().playMs());
    }

    @Test
    void 入驻超过三天不能补填但已绑定的不受影响() {
        host.player(1, "Alice");
        site.put(1, "/me/code", "alicecode");
        host.player(2, "Bob");
        host.joined.put("2", System.currentTimeMillis() - 3 * DAY - 60_000);
        FakeHost.Reply late = site.bind(2, "alicecode");
        assertEquals(409, late.status());
        assertTrue(String.valueOf(late.body().get("message")).contains("超过 3 天"));
        assertEquals(false, site.get(2, "/me/invitation").data().get("canBind"));
        host.player(3, "Carol");
        host.joined.put("3", System.currentTimeMillis() - 2 * DAY);
        assertEquals(true, site.get(3, "/me/invitation").data().get("canBind"));
        assertEquals(200, site.bind(3, "alicecode").status());
        host.joined.put("3", System.currentTimeMillis() - 30 * DAY);
        assertEquals(200, site.bind(3, "alicecode").status(), "重复提交同一个邀请人仍然成功");
        host.user(4, "Dave");
        assertEquals(200, site.bind(4, "alicecode").status(), "正在注册、还没开通的不限");
    }

    @Test
    void 邀请码和邀请人可供游戏内查询() {
        invited();
        host.user(5, "Newbie");
        assertEquals("alicecode", site.api().code("1"));
        assertEquals("", site.api().code("5"));
        assertEquals("Alice", site.api().inviterName("2"));
        assertEquals("", site.api().inviterName("1"));
    }

    private static String text(FakeHost.Reply reply, String key) {
        assertEquals(200, reply.status(), String.valueOf(reply.body()));
        return (String) reply.data().get(key);
    }

    private interface Step<T> { T run(int index) throws Exception; }

    private static <T> List<T> race(int count, Step<T> step) throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(count)) {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 1; i <= count; i++) {
                int index = i;
                futures.add(pool.submit((Callable<T>) () -> { gate.await(); return step.run(index); }));
            }
            gate.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) results.add(future.get());
            return results;
        }
    }
}
