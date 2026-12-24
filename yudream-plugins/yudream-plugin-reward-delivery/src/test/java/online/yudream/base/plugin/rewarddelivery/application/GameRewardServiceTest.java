package online.yudream.base.plugin.rewarddelivery.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.registrationprovision.api.WebsiteRoles;
import online.yudream.base.plugin.rewarddelivery.infrastructure.GameRewardRepository;
import online.yudream.base.plugin.rewarddelivery.interfaces.GameRewardController;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.http.PluginHttpRequest;
import online.yudream.base.plugin.spi.http.PluginHttpResponse;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** 同一份奖励只能成功一次：重复点击、两个服同时请求、断线重来、旧记录已领过。 */
class GameRewardServiceTest {
    static final String TOKEN = "test-token-test-token-test-token-0001", MAIN = "a".repeat(32), ALT = "b".repeat(32), OTHER = "c".repeat(32);
    static final String S1 = UUID.randomUUID().toString(), S2 = UUID.randomUUID().toString();
    static final String V1 = "BV1TEST00001", V2 = "BV1TEST00002";
    @TempDir Path dir;
    final Store store = new Store();
    final Map<String, WebsiteRoles.RoleLogin> roles = new ConcurrentHashMap<>();
    final List<BilibiliTripleApi.Completion> done = new CopyOnWriteArrayList<>();
    final List<String> asked = new CopyOnWriteArrayList<>(); final Map<String, Long> expired = new ConcurrentHashMap<>(); boolean known; BilibiliTripleApi.SavedLogin login; String autoState = "";
    GameRewardRepository repository; GameKits kits; BridgeAccess access; GameRewardService service;

    /** 与 Mongo 实现一致：数组字段按元素匹配；每次读写让出线程以放大竞争。 */
    static final class Store implements PluginDocumentStore {
        final Map<String, Map<String, Object>> rows = new ConcurrentSkipListMap<>();
        private static void pause() { try { Thread.sleep(1); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
        public Map<String, Object> save(String c, String id, Map<String, Object> d) { pause(); var copy = new LinkedHashMap<>(d); copy.put("id", id); rows.put(c + "/" + id, copy); return copy; }
        public Optional<Map<String, Object>> findById(String c, String id) { var found = Optional.ofNullable(rows.get(c + "/" + id)).<Map<String, Object>>map(LinkedHashMap::new); pause(); return found; }
        public List<Map<String, Object>> findAll(String c, int p, int s) { return page(rows(c), p, s); }
        public List<Map<String, Object>> findByField(String c, String f, Object v, int p, int s) {
            var found = page(rows(c).stream().filter(row -> v.equals(row.get(f)) || row.get(f) instanceof List<?> list && list.contains(v)).toList(), p, s); pause(); return found;
        }
        List<Map<String, Object>> rows(String c) { return rows.entrySet().stream().filter(e -> e.getKey().startsWith(c + "/")).<Map<String, Object>>map(e -> new LinkedHashMap<>(e.getValue())).toList(); }
        private static List<Map<String, Object>> page(List<Map<String, Object>> all, int p, int s) { return all.stream().skip((p - 1L) * s).limit(s).toList(); }
        public long count(String c) { return rows(c).size(); }
        public void delete(String c, String id) { rows.remove(c + "/" + id); }
        public synchronized boolean updateIfFieldAtMost(String c, String id, String f, long max, Map<String, Object> d) {
            var old = rows.get(c + "/" + id);
            if (old == null || ((Number) old.get(f)).longValue() > max) return false;
            save(c, id, d); return true;
        }
    }

    @SuppressWarnings("unchecked") static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) { return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler); }

    @BeforeEach void setup() throws Exception {
        role("42", MAIN, "Main", true, false); role("42", ALT, "Alt", false, false); role("43", OTHER, "Other", true, false);
        WebsiteRoles website = proxy(WebsiteRoles.class, (p, m, a) -> switch (m.getName()) {
            case "roleLogin" -> Optional.ofNullable(roles.get((String) a[0]));
            case "roleLogins" -> roles.values().stream().filter(role -> role.owner().equals(a[0])).toList();
            default -> throw new UnsupportedOperationException(m.getName());
        });
        BilibiliTripleApi triple = new BilibiliTripleApi() {
            public boolean enabled() { return true; }
            public Optional<Evidence> evidence(String userId) { return Optional.empty(); }
            public List<Completion> completions(String userId) { return done.stream().filter(row -> row.userId().equals(userId)).toList(); }
            public List<Completion> recentCompletions(long since) { return done.stream().filter(row -> row.verifiedAt() >= since).toList(); }
            public List<PromoVideo> promoVideos() { return List.of(new PromoVideo(V1, "一"), new PromoVideo(V2, "二")); }
            public Optional<Profile> account(String userId) { return known ? Optional.of(new Profile("1001", "甲", "", false)) : Optional.empty(); }
            public Optional<SavedLogin> savedLogin(String userId) { return Optional.ofNullable(login); }
            public String autoCheck(String userId, List<String> bvids) { asked.add(userId + bvids); return autoState; }
            public Map<String, Long> recentlyExpired(long since) { return expired; }
            public void forgetLogin(String userId) { asked.add("forget " + userId); }
        };
        PluginContext context = proxy(PluginContext.class, (p, m, a) -> {
            if (!m.getName().equals("service")) throw new UnsupportedOperationException(m.getName());
            return a[1] == WebsiteRoles.class ? Optional.of(website) : a[1] == BilibiliTripleApi.class ? Optional.of(triple) : Optional.empty();
        });
        enable(true);
        access = new BridgeAccess(dir.resolve("reward-delivery.properties"));
        repository = new GameRewardRepository(store); kits = new GameKits(repository);
        service = new GameRewardService(context, repository, kits, access);
        kits.save(Map.of("kit_key", "triple", "vault_amount", 2200, "commands", List.of("lp user {player} parent addtemp fly 2d | 2天飞行")));
    }
    void role(String owner, String uuid, String name, boolean primary, boolean locked) { roles.put(uuid, new WebsiteRoles.RoleLogin(owner, uuid, name, primary, locked, "")); }
    void enable(boolean on) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(TOKEN.getBytes()));
        Files.writeString(dir.resolve("reward-delivery.properties"), "enabled=" + on + "\nbridgeTokenSha256=" + hash + "\n");
    }
    void complete(String owner, String mid, String bvid) { done.add(new BilibiliTripleApi.Completion(owner, mid, bvid, System.currentTimeMillis())); }
    @SuppressWarnings("unchecked") List<Map<String, Object>> sync(String uuid, String server) { return (List<Map<String, Object>>) service.sync(uuid, server, "测试服").get("grants"); }
    String report(Map<String, Object> grant, String server, List<String> steps, String status) {
        return (String) service.report((String) grant.get("id"), (String) grant.get("claim"), server, steps, status, "").get("status");
    }

    String notice(String uuid) { return (String) service.sync(uuid, S1, "测试服").get("notice"); }

    @Test void joiningChecksOnlyVideosNobodyInThisIdentityHasClaimed() {
        sync(MAIN, S1); assertEquals(List.of("42[" + V1 + ", " + V2 + "]"), asked); asked.clear();
        complete("42", "1001", V1); sync(MAIN, S1); assertEquals(List.of("42[" + V2 + "]"), asked, "刚核验过、这次就会发的也不再查"); asked.clear();
        sync(MAIN, S1); assertEquals(List.of("42[" + V2 + "]"), asked, "正在发或已发过的视频不再查"); asked.clear();
        // 旧站导入的记录只有 B 站 UID 对得上，也算领过
        store.save("game_grants", "legacy:1", new LinkedHashMap<>(Map.of("status", "LEGACY", "owner", "", "keys", List.of("triple:" + V2 + ":b:1001"), "revision", 0L)));
        login = new BilibiliTripleApi.SavedLogin("1001", "甲", true); sync(MAIN, S1); assertTrue(asked.isEmpty(), "全领过了就不请求 B 站");
    }
    @Test void nothingIsCheckedWhileRewardsAreOffOrTheKitIsEmpty() throws Exception {
        enable(false); sync(MAIN, S1); enable(true); kits.save(Map.of("kit_key", "triple", "vault_amount", 0)); sync(MAIN, S1);
        assertTrue(asked.isEmpty());
    }
    @Test void expiredLoginIsAnnouncedOnceToOnlinePlayersAndAgainLater() {
        assertEquals("", notice(MAIN));
        autoState = "rescan"; expired.put("42", System.currentTimeMillis() + 5);
        assertEquals(Set.of(MAIN, ALT), Set.copyOf(service.ready()));
        assertTrue(notice(MAIN).contains("/gw bind")); assertEquals("", notice(MAIN), "换服、重连不刷屏");
        expired.put("42", System.currentTimeMillis() - 1000); assertTrue(service.ready().isEmpty(), "提醒过就不再催");
    }
    @Test void onlyFormerBilibiliUsersAreAskedToScanAgain() {
        autoState = "none"; assertEquals("", notice(MAIN)); known = true; assertTrue(notice(MAIN).contains("重新扫一次码")); assertEquals("", notice(ALT));
    }
    @Test void playersAreToldWhenTheSiteCannotCheck() { autoState = "unavailable"; assertTrue(notice(MAIN).contains("恢复后会补发")); assertEquals("", notice(MAIN)); }
    @Test void unbindingInGameForgetsTheLogin() { service.forget(ALT); assertEquals(List.of("forget 42"), asked); assertThrows(RuntimeException.class, () -> service.forget("f".repeat(32))); }

    @Test void eachVideoIsPaidOncePerPerson() {
        complete("42", "1001", V1); complete("42", "1001", V2);
        var grants = sync(MAIN, S1);
        assertEquals(List.of(V1, V2), grants.stream().map(grant -> grant.get("subject")).toList());
        assertEquals(List.of("vault", "cmd:0"), grants.getFirst().get("steps"));
        for (var grant : grants) assertEquals("DELIVERED", report(grant, S1, List.of("vault", "cmd:0"), "DELIVERED"));
        assertTrue(sync(MAIN, S1).isEmpty());
        assertTrue(sync(ALT, S1).isEmpty(), "小号不能再领一份");
        complete("42", "2002", V1);
        assertTrue(sync(MAIN, S1).isEmpty(), "换一个 B 站号也不能再领");
        complete("43", "1001", V1);
        assertTrue(sync(OTHER, S1).isEmpty(), "同一个 B 站号换官网账号也不能再领");
    }

    @Test void repeatedRequestsGetTheSameClaimAndNeverASecondGrant() throws Exception {
        complete("42", "1001", V1);
        var claims = ConcurrentHashMap.<Object>newKeySet();
        try (var pool = Executors.newFixedThreadPool(16)) {
            var jobs = new ArrayList<Callable<Void>>();
            for (int i = 0; i < 64; i++) jobs.add(() -> { sync(MAIN, S1).forEach(grant -> claims.add(grant.get("claim"))); return null; });
            for (var job : pool.invokeAll(jobs)) job.get();
        }
        assertEquals(1, claims.size());
        assertEquals(1, store.count(GameRewardRepository.GRANTS));
    }

    @Test void onlyOneOfTwoServersGetsTheReward() throws Exception {
        for (int round = 0; round < 20; round++) {
            store.rows.keySet().removeIf(key -> key.startsWith(GameRewardRepository.GRANTS)); done.clear(); complete("42", "1001", V1);
            try (var pool = Executors.newFixedThreadPool(8)) {
                var jobs = new ArrayList<Callable<Integer>>();
                for (int i = 0; i < 8; i++) { String server = i % 2 == 0 ? S1 : S2, uuid = i % 4 < 2 ? MAIN : ALT; jobs.add(() -> sync(uuid, server).size() > 0 ? (server + uuid).hashCode() : 0); }
                var winners = new HashSet<Integer>();
                for (var job : pool.invokeAll(jobs)) if (job.get() != 0) winners.add(job.get());
                assertEquals(1, winners.size());
            }
        }
    }

    @Test void unfinishedRewardResumesOnTheSameServerWithDoneSteps() {
        complete("42", "1001", V1);
        var first = sync(MAIN, S1).getFirst();
        assertEquals("OPEN", report(first, S1, List.of("vault"), "OPEN"));
        assertTrue(sync(MAIN, S2).isEmpty(), "没发完的奖励不会转给别的服");
        assertTrue(sync(ALT, S1).isEmpty(), "也不会转给另一个角色");
        var again = sync(MAIN, S1).getFirst();
        assertEquals(first.get("claim"), again.get("claim"));
        assertEquals(List.of("vault"), again.get("done"));
        assertEquals("DELIVERED", report(again, S1, List.of("cmd:0"), "DELIVERED"));
        assertEquals("DELIVERED", report(again, S1, List.of("cmd:0"), "DELIVERED"), "回执可以重复提交");
        assertTrue(sync(MAIN, S1).isEmpty());
    }

    String message(String uuid, String server) { return (String) service.sync(uuid, server, "测试服").get("message"); }
    @SuppressWarnings("unchecked") String state(String uuid) { return (String) ((List<Map<String, Object>>) service.menu(uuid).get("videos")).getFirst().get("state"); }
    @Test void playersAreToldWhyNothingArrives() throws Exception {
        assertEquals("", message(MAIN, S1)); assertEquals("", state(MAIN));
        complete("42", "1001", V1);
        enable(false); assertTrue(message(MAIN, S1).contains("还没有开放")); enable(true);
        kits.save(Map.of("kit_key", "triple", "vault_amount", 0)); assertTrue(message(MAIN, S1).contains("还没有配置好"));
        kits.save(Map.of("kit_key", "triple", "vault_amount", 5));
        var grant = sync(MAIN, S1).getFirst(); assertEquals("", message(MAIN, S1), "这台服正在发"); assertEquals("OPEN", state(MAIN));
        assertTrue(message(MAIN, S2).contains("测试服的Main")); assertTrue(message(ALT, S1).contains("测试服的Main"));
        report(grant, S1, List.of(), "REVIEW"); assertTrue(message(MAIN, S1).contains("管理员核对")); assertEquals("REVIEW", state(ALT));
        service.resolve((String) grant.get("id"), "retry", "测试", "1"); var moved = sync(ALT, S2).getFirst(); assertTrue(message(MAIN, S1).contains("测试服的Alt"), "改派后说的是新角色");
        report(moved, S2, List.of("vault"), "DELIVERED"); assertEquals("", message(MAIN, S1)); assertEquals("DELIVERED", state(MAIN));
    }

    @Test void incompleteDeliveredReportGoesToReview() {
        complete("42", "1001", V1);
        assertEquals("REVIEW", report(sync(MAIN, S1).getFirst(), S1, List.of("vault"), "DELIVERED"));
        assertTrue(sync(MAIN, S1).isEmpty(), "说不清的不自动重发");
    }

    @Test void administratorCanRetryOrCloseAndOldServerIsCutOff() {
        complete("42", "1001", V1);
        var grant = sync(MAIN, S1).getFirst();
        report(grant, S1, List.of("vault"), "REVIEW");
        String id = (String) grant.get("id");
        assertThrows(IllegalArgumentException.class, () -> service.resolve(id, "retry", " ", "1"));
        service.resolve(id, "retry", "日志确认指令没有执行", "1");
        assertEquals("UNKNOWN", report(grant, S1, List.of("cmd:0"), "DELIVERED"), "旧编号作废");
        var moved = sync(ALT, S2).getFirst();
        assertNotEquals(grant.get("claim"), moved.get("claim"));
        assertEquals(List.of("vault"), moved.get("done"));
        assertTrue(sync(MAIN, S1).isEmpty());
        service.resolve(id, "close", "已人工补发", "1");
        assertTrue(sync(ALT, S2).isEmpty());
        assertThrows(IllegalStateException.class, () -> service.resolve(id, "retry", "再来一次", "1"));
        assertEquals(2, store.count(GameRewardRepository.AUDIT));
    }

    @Test void importedLegacyClaimsBlockByAccountUidOrUuid() {
        legacy("1", List.of("triple:" + V1 + ":o:42")); legacy("2", List.of("triple:" + V2 + ":b:1001")); legacy("3", List.of("newbie:newbie:p:" + OTHER));
        kits.save(Map.of("kit_key", "newbie", "vault_amount", 1));
        complete("42", "1001", V1); complete("42", "1001", V2);
        assertEquals(List.of("newbie"), sync(MAIN, S1).stream().map(grant -> grant.get("type")).toList());
        assertTrue(sync(OTHER, S1).isEmpty());
        legacy("4", List.of("triple:" + V1 + ":p:" + ALT));
        store.delete(GameRewardRepository.GRANTS, "legacy:1");
        assertTrue(sync(MAIN, S1).stream().noneMatch(grant -> grant.get("type").equals("triple")), "名下任一角色领过都算");
    }
    void legacy(String id, List<String> keys) { store.save(GameRewardRepository.GRANTS, "legacy:" + id, Map.of("status", "LEGACY", "keys", keys, "owner", "", "revision", 0L)); }

    @Test void newbieKitIsForThePrimaryRoleOnly() {
        kits.save(Map.of("kit_key", "newbie", "items", List.of(Base64.getEncoder().encodeToString(new byte[]{1}))));
        assertTrue(sync(ALT, S1).isEmpty());
        assertEquals(List.of("items"), sync(MAIN, S1).getFirst().get("steps"));
    }

    @Test void nothingIsPaidWhileDisabledLockedUnregisteredOrWithoutKit() throws Exception {
        complete("42", "1001", V1);
        enable(false);
        assertTrue(sync(MAIN, S1).isEmpty()); assertTrue(service.ready().isEmpty());
        enable(true);
        role("42", MAIN, "Main", true, true);
        assertTrue(sync(MAIN, S1).isEmpty());
        assertTrue(sync("d".repeat(32), S1).isEmpty());
        store.delete(GameRewardRepository.KITS, "triple");
        assertTrue(sync(ALT, S1).isEmpty());
        assertEquals(0, store.count(GameRewardRepository.GRANTS), "没配礼包时不占用领取机会");
        kits.save(Map.of("kit_key", "triple", "vault_amount", 5));
        assertEquals(1, sync(ALT, S1).size(), "条件恢复后照常补发");
        assertFalse(new BridgeAccess(dir.resolve("missing")).enabled());
    }

    @Test void readyListsOnlyUnpaidPlayers() {
        complete("42", "1001", V1);
        assertEquals(Set.of(MAIN, ALT), Set.copyOf(service.ready()));
        sync(MAIN, S1);
        assertTrue(service.ready().isEmpty());
    }

    @Test void kitChangesDoNotAffectARewardAlreadyStarted() {
        complete("42", "1001", V1);
        sync(MAIN, S1);
        kits.save(Map.of("kit_key", "triple", "vault_amount", 1));
        assertEquals(2200, ((Map<?, ?>) sync(MAIN, S1).getFirst().get("kit")).get("vault_amount"));
    }

    @Test void kitContentIsValidated() {
        for (var bad : List.<Map<String, Object>>of(Map.of("kit_key", "video:" + V1, "vault_amount", 1), Map.of("kit_key", "triple", "vault_amount", -1),
                Map.of("kit_key", "triple", "items", List.of("不是 base64")), Map.of("kit_key", "triple", "commands", List.of("say 1\nop x"))))
            assertThrows(IllegalArgumentException.class, () -> kits.save(bad));
        assertEquals(List.of(Map.of("command", "lp user {player} parent addtemp fly 2d", "note", "2天飞行")), kits.view("triple").get("commands"));
    }

    @Test void bridgeNeedsTheToken() throws Exception {
        complete("42", "1001", V1);
        var controller = new GameRewardController(service, kits, access);
        String body = new ObjectMapper().writeValueAsString(Map.of("uuid", MAIN, "instance", S1, "server", "测试服"));
        assertEquals(403, controller.sync(request(body, "")).status());
        assertEquals(403, controller.sync(request(body, TOKEN + "x")).status());
        PluginHttpResponse ok = controller.sync(request(body, TOKEN));
        assertEquals(200, ok.status());
        assertEquals(1, ((List<?>) ((Map<?, ?>) ok.body()).get("grants")).size());
        assertEquals(409, controller.sync(request("{\"uuid\":\"x\"}", TOKEN)).status());
    }
    static PluginHttpRequest request(String body, String token) { return new PluginHttpRequest("POST", "/bridge/sync", Map.of("x-reward-token", List.of(token)), Map.of(), body, null); }
}
