package online.yudream.base.plugin.bilibilitriple;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import online.yudream.base.plugin.bilibilitriple.application.*;
import online.yudream.base.plugin.bilibilitriple.infrastructure.*;
import online.yudream.base.plugin.bilibilitriple.risk.*;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** 扫一次以后自动检测：凭证的保存、删除和泄露检查。会话都是假的，不访问 B 站。 */
class SavedLoginTest {
    static final String SESS = "SECRETSESS%2C1815000000%2Cabc*11", BUVID = "SECRETBUVID", USER = "42", V1 = "BV1TEST00001", V2 = "BV1TEST00002";

    /** 与平台 PluginSecretCipher 相同：AES-256-GCM、12 字节随机数、插件和键名作为附加校验数据。 */
    static class Vault implements PluginSecretStore {
        record Row(byte[] iv, byte[] data) { }
        final Map<String, Row> rows = new ConcurrentHashMap<>(); byte[] key; boolean dieOnPut;
        Vault(byte[] key) { this.key = key; }
        private byte[] crypt(int mode, String name, byte[] iv, byte[] in) {
            if (key == null) throw new IllegalStateException("YUDREAM_CREDENTIAL_KEY must be configured before writing plugin secrets");
            try { var c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv)); c.updateAAD(("plugin:bilibili-triple:" + name).getBytes(StandardCharsets.UTF_8)); return c.doFinal(in); }
            catch (java.security.GeneralSecurityException e) { throw new IllegalStateException("Plugin secret operation failed", e); }
        }
        public void put(String name, byte[] plain) { if (dieOnPut && name.startsWith("login-") && !name.startsWith("login-key")) throw new Error("killed"); byte[] iv = new byte[12]; new SecureRandom().nextBytes(iv); rows.put(name, new Row(iv, crypt(Cipher.ENCRYPT_MODE, name, iv, plain))); }
        public Optional<byte[]> get(String name) { var row = rows.get(name); return row == null ? Optional.empty() : Optional.of(crypt(Cipher.DECRYPT_MODE, name, row.iv(), row.data())); }
        public boolean delete(String name) { return rows.remove(name) != null; }
    }
    static byte[] key(int fill) { byte[] key = new byte[32]; Arrays.fill(key, (byte) fill); return key; }

    final BilibiliFlowTest.Documents docs = new BilibiliFlowTest.Documents(); final BilibiliFlowTest.Time time = new BilibiliFlowTest.Time();
    final Vault vault = new Vault(key(1)); final ObjectMapper json = new ObjectMapper();
    final SettingsService settings = new SettingsService(docs, new online.yudream.base.plugin.bilibilitriple.infrastructure.JsonSupport(json));
    final List<String> asked = new CopyOnWriteArrayList<>(); final Set<String> completed = new HashSet<>(Set.of(V1));
    String mid = "100001", sess = SESS; String gone = ""; RuntimeException upstream, polling; Runnable during = () -> { }, checking = () -> { };
    final BiliGateway gateway = new BiliGateway() {
        public List<Comment> recentComments(String bvid, long from) { return List.of(); }
        public Qr generateQr() { return new Qr("https://passport.bilibili.com/x", "SECRETQRKEY", "SECRETQRCOOKIE", time.millis() + 180000); }
        public Login pollQr(String key, String cookie) { if (polling != null) throw polling; return new Login("success", "ok", new Session(mid, "昵称" + mid, sess, BUVID), ""); }
        public boolean completed(Session session, String bvid, int coins) { asked.add(session.mid() + ":" + bvid); assertEquals(sess, session.sessdata()); during.run(); if (upstream != null) throw upstream; if (bvid.equals(gone)) throw new BiliFailure(BiliFailure.REJECTED, 502, "代码 -404", 0); return completed.contains(bvid); }
        public List<Video> checkTriples(Session session, List<String> bvids, int coins) { checking.run(); if (upstream != null) throw upstream; return bvids.stream().map(v -> new Video(v, true, 1, true, completed.contains(v))).toList(); }
    };
    final UidRegistry uids = new UidRegistry(docs); final MediaCache media = new MediaCache(docs, gateway, time);
    LoginStore logins; TripleService service;
    @BeforeEach void boot() { settings.update(Map.of("bvids", List.of(V1, V2), "windowMax", 30)); restart(); }
    @AfterEach void close() { media.close(); }
    void restart() { logins = new LoginStore(docs, vault, json, time); service = new TripleService(docs, settings, gateway, new BindingRepository(docs, vault), new SessionVault(vault, json), time, uids, media, logins); }
    Map<String, Object> scan(String user) { time.at += 70_000; var qr = service.startQr(user, true, true); time.at += 4000; return service.pollQr(user, (String) qr.get("ticket")); }
    boolean stored(String user) { return vault.rows.containsKey("login-" + user); }
    String auto(String... bvids) { return service.autoCheck(USER, List.of(bvids)); }

    @Test void scanOnceThenEveryJoinIsAutomatic() {
        assertEquals(true, scan(USER).get("saved"));
        assertTrue(stored(USER)); assertFalse(vault.rows.containsKey("pending-" + USER), "不留第二份");
        restart(); time.at += 10 * 86_400_000L;
        assertEquals("queued", auto(V1, V2)); assertTrue(service.auto().runNext());
        assertEquals(List.of("100001:" + V1, "100001:" + V2), asked);
        assertEquals(List.of(V1), service.completions(USER).stream().map(done -> done.bvid()).toList());
        assertEquals(1, service.recentCompletions(time.at - 1000).size());
        // 还没做完的视频：四小时内进服不再打扰 B 站，到点再查；换了宣传视频立即查一次
        assertEquals("", auto(V2)); time.at += 4 * 3_600_000L; assertEquals("queued", auto(V2)); service.auto().runNext(); assertEquals("", auto(V2));
        settings.update(Map.of("bvids", List.of(V2, "BV1TEST00003"))); assertEquals("queued", auto(V2));
        asked.clear(); assertEquals("", auto()); // 都领过了就不查
        assertTrue(asked.isEmpty());
    }

    @Test void onlyWhatIsNeededIsStoredAndEveryWriteUsesANewNonce() throws Exception {
        scan(USER); var first = vault.rows.get("login-" + USER);
        var saved = json.readTree(vault.get("login-" + USER).orElseThrow());
        assertEquals(Set.of("mid", "name", "sessdata", "buvid3"), Set.copyOf(iterate(saved.fieldNames())));
        scan(USER); var second = vault.rows.get("login-" + USER);
        assertFalse(Arrays.equals(first.iv(), second.iv())); assertFalse(Arrays.equals(first.data(), second.data()));
        assertFalse(new String(second.data(), StandardCharsets.ISO_8859_1).contains("SECRETSESS"));
    }
    static List<String> iterate(Iterator<String> names) { var out = new ArrayList<String>(); names.forEachRemaining(out::add); return out; }

    @Test void missingKeyStopsScanningAndNeverFallsBackToPlainText() {
        vault.key = null; restart();
        var refused = assertThrows(BiliFailure.class, () -> service.startQr(USER, true, true));
        assertTrue(refused.getMessage().contains("联系管理员")); assertFalse(refused.getMessage().contains("YUDREAM"), "玩家不需要看到配置名");
        assertTrue(vault.rows.isEmpty()); assertTrue(asked.isEmpty());
        assertTrue(logins.keyProblem().contains("YUDREAM_CREDENTIAL_KEY")); assertEquals("MISSING", service.autoState().get("key"));
        assertTrue(service.withKeyNotice(settings.schema()).toString().contains("⚠ 服务器没有配置加密密钥"));
        assertFalse(settings.schema().toString().contains("⚠"));
    }
    @Test void losingTheKeyKeepsCredentialsAndTellsThePlayer() {
        scan(USER); vault.key = null; restart();
        assertEquals("unavailable", auto(V1)); assertFalse(service.auto().runNext());
        assertEquals(false, service.status(USER).get("autoCheck")); assertTrue(service.status(USER).get("login").toString().contains("暂时不能自动检测"));
        assertTrue(stored(USER)); vault.key = key(1); restart(); assertEquals("queued", auto(V1));
    }
    @Test void wrongKeyKeepsCredentialsUntilTheRightKeyIsBack() {
        scan(USER); vault.key = key(2); restart();
        assertEquals("unavailable", auto(V1)); assertThrows(BiliFailure.class, () -> service.check(USER));
        assertTrue(stored(USER), "密钥配错时不能把大家的登录都删了"); assertTrue(asked.isEmpty());
        // 注册用的扫码核验不受影响，但这次不保存
        time.at += 70_000; var qr = service.startQr("77", true, true); assertEquals(false, qr.get("remember")); assertFalse(qr.get("notice").toString().isEmpty());
        mid = "200002"; time.at += 4000; assertNull(service.pollQr("77", (String) qr.get("ticket")).get("saved")); assertFalse(stored("77"));
        assertTrue(service.scanActive("77"));
        vault.key = key(1); restart(); assertEquals("queued", auto(V1)); service.auto().runNext(); assertEquals(1, asked.size());
    }
    @Test void keyGoingWrongWhileRunningDoesNotDeleteAnything() {
        scan(USER); auto(V1); assertEquals(LoginStore.Key.READY, logins.key());
        vault.key = key(2); assertThrows(BiliFailure.class, () -> service.auto().runNext());
        assertTrue(stored(USER)); assertTrue(logins.find(USER).orElseThrow().usable()); assertTrue(asked.isEmpty());
    }
    @Test void tamperedCredentialIsDeletedAndThePlayerIsAsked() {
        scan(USER); var row = vault.rows.get("login-" + USER); row.data()[3] ^= 1;
        assertEquals("queued", auto(V1)); assertFalse(service.auto().runNext());
        assertTrue(asked.isEmpty()); assertFalse(stored(USER)); assertEquals("rescan", auto(V1));
        assertTrue(service.recentlyExpired(time.at - 1).containsKey(USER));
        assertTrue(service.status(USER).get("login").toString().contains("重新扫一次码"));
    }
    @Test void credentialCannotBeMovedToAnotherAccount() {
        scan(USER); mid = "200002"; scan("77");
        vault.rows.put("login-" + USER, vault.rows.get("login-77"));
        auto(V1); service.auto().runNext(); assertTrue(asked.isEmpty()); assertFalse(stored(USER)); assertTrue(stored("77"));
    }

    @Test void expiredLoginIsDeletedAtOnceAndNoticed() {
        scan(USER); upstream = BiliFailure.expired(); auto(V1); service.auto().runNext();
        assertFalse(stored(USER)); assertEquals("rescan", auto(V1)); assertTrue(service.recentlyExpired(time.at - 1).containsKey(USER)); assertFalse(service.scanActive(USER));
        upstream = null; scan(USER); assertEquals("queued", auto(V1)); assertEquals("", ((Map<?, ?>) service.status(USER).get("login")).get("message"));
    }
    @Test void manualCheckAlsoDeletesAnExpiredLogin() {
        scan(USER); time.at += 11_000; upstream = BiliFailure.expired();
        assertThrows(BiliFailure.class, () -> service.check(USER)); assertFalse(stored(USER));
        time.at += 70_000; assertTrue(assertThrows(IllegalArgumentException.class, () -> service.check(USER)).getMessage().contains("已失效"));
    }
    @Test void loginsOfPlayersWhoNeverReturnArePurgedOnTheirExpiryDate() {
        scan(USER); assertEquals(1_815_000_000_000L, logins.find(USER).orElseThrow().expiresAt());
        assertEquals(0, logins.purge()); time.at = 1_815_000_000_001L; assertEquals(1, logins.purge()); assertFalse(stored(USER)); assertEquals("rescan", auto(V1));
    }

    @Test void unbindingDeletesEverythingEvenDuringACheck() {
        scan(USER); service.forgetLogin(USER);
        assertFalse(stored(USER)); assertEquals("none", auto(V1)); assertFalse(service.status(USER).containsKey("login")); assertFalse(service.status(USER).containsKey("candidate"));
        assertTrue(uids.owns(USER, "100001"), "归属记录保留，防止换号重复领");
        scan(USER); auto(V1, V2); during = () -> service.reset(USER); service.auto().runNext();
        assertFalse(stored(USER)); assertTrue(service.completions(USER).isEmpty()); assertTrue(logins.find(USER).isEmpty()); assertEquals(1, asked.size());
    }
    @Test void unbindingStopsTheRemainingVideosAtOnce() {
        completed.clear(); scan(USER); auto(V1, V2); during = () -> service.reset(USER); service.auto().runNext();
        assertEquals(List.of("100001:" + V1), asked, "解绑后不再用内存里的登录查剩下的视频");
    }
    @Test void oneBrokenVideoDoesNotHideTheOthers() {
        scan(USER); completed.add(V2); gone = V1; auto(V1, V2); service.auto().runNext();
        assertEquals(List.of(V2), service.completions(USER).stream().map(done -> done.bvid()).toList());
        assertTrue(stored(USER)); assertEquals("", auto(V1), "被删的视频不会让每次进服都去查");
    }
    @Test void dyingBetweenTheTwoWritesNeverLeavesAnOwnerlessCredential() {
        scan(USER); service.reset(USER);
        // 资料写好、凭证还没写时被杀：下次检测发现没有凭证，提醒重新扫码
        vault.dieOnPut = true; assertThrows(Error.class, () -> scan(USER)); vault.dieOnPut = false; restart();
        assertFalse(stored(USER)); auto(V1); assertFalse(service.auto().runNext()); assertTrue(asked.isEmpty()); assertEquals("rescan", auto(V1));
    }
    @Test void sessionsLeftByOldBindingsAreDeletedOnStartup() {
        vault.put("binding-old", "old session".getBytes()); docs.save("ownership", "global", Map.of("revision", 1L, "bindings", List.of(Map.of("userId", USER, "mid", "100001", "name", "旧", "secretRef", "binding-old", "boundAt", 1L))));
        restart(); assertFalse(vault.rows.containsKey("binding-old")); assertFalse(service.scanActive(USER)); assertEquals(true, service.status(USER).get("bound"), "归属记录不变");
    }
    @Test void abandonedTemporarySessionsArePurged() {
        var qr = service.startQr(USER, true, false); time.at += 4000; service.pollQr(USER, (String) qr.get("ticket")); assertTrue(vault.rows.containsKey("pending-" + USER));
        service.purge(); assertTrue(service.scanActive(USER), "没过期的不动"); time.at += 31 * 60_000; service.purge(); assertFalse(vault.rows.containsKey("pending-" + USER)); assertTrue(docs.findAll("temporary", 1, 10).isEmpty());
        time.at += 70_000; service.startQr(USER, true, true); service.purge(); assertTrue(vault.rows.containsKey("pending-" + USER)); time.at += 180_001; service.purge(); assertFalse(vault.rows.containsKey("pending-" + USER), "没扫的二维码也清掉");
    }
    @Test void shortOutagesWhilePollingKeepTheQrCodeAlive() {
        time.at += 70_000; String ticket = (String) service.startQr(USER, true, true).get("ticket");
        assertEquals("waiting", service.pollScan(USER, ticket).get("status"), "查得太快"); time.at += 4000;
        polling = new BiliFailure(BiliFailure.UNREACHABLE, 502, "B站连接失败，请稍后重试", 0); assertEquals("waiting", service.pollScan(USER, ticket).get("status")); time.at += 4000;
        polling = null; assertEquals("success", service.pollScan(USER, ticket).get("status")); assertThrows(IllegalArgumentException.class, () -> service.pollScan(USER, "x"));
    }
    /** Cookie 里有非法字符时，JDK 的报错带着整段 Cookie；到玩家那里只能是一句普通提示。 */
    @Test void aMalformedCookieIsNotEchoedInTheError() {
        try (var client = new BilibiliClient(json, new UpstreamGuard(docs, settings, java.time.Clock.systemUTC()), java.time.Clock.systemUTC())) {
            var bad = new BiliGateway.Session("1", "n", "SECRET\nSESS", BUVID);
            for (org.junit.jupiter.api.function.Executable call : List.<org.junit.jupiter.api.function.Executable>of(() -> client.completed(bad, "BV1pYeL6vEcT", 1), () -> client.checkTriples(bad, List.of("BV1pYeL6vEcT"), 1))) {
                var text = new StringWriter(); assertThrows(BiliFailure.class, call).printStackTrace(new PrintWriter(text)); assertFalse(text.toString().contains("SECRET"));
            }
        }
    }
    @Test void unbindingDoesNotWaitForAnotherPlayersCheck() throws Exception {
        scan(USER); var entered = new CountDownLatch(1); var release = new CountDownLatch(1); mid = "200002"; scan("77"); time.at += 11_000;
        checking = () -> { entered.countDown(); try { release.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); } };
        try (var pool = Executors.newFixedThreadPool(2)) {
            pool.submit(() -> service.check("77")); entered.await(); var unbind = pool.submit(() -> service.reset(USER));
            long end = System.nanoTime() + 5_000_000_000L; while (stored(USER) && System.nanoTime() < end) Thread.sleep(5);
            boolean gone = !stored(USER); release.countDown(); unbind.get(); assertTrue(gone);
        }
    }
    @Test void switchingAccountReplacesTheOldCredential() throws Exception {
        // 早就登记过两个号的玩家可以换着用
        uids.restore("300003", USER, "", "review", 1); uids.restore("400004", USER, "", "review", 1); uids.restore("100001", USER, "", "review", 1);
        scan(USER); String before = logins.find(USER).orElseThrow().id(); mid = "300003"; scan(USER);
        assertEquals("300003", json.readTree(vault.get("login-" + USER).orElseThrow()).get("mid").asText()); assertNotEquals(before, logins.find(USER).orElseThrow().id());
        // 没同意保存的扫码换了号，旧号的登录也要删
        mid = "400004"; time.at += 70_000; var qr = service.startQr(USER, true, false); time.at += 4000; service.pollQr(USER, (String) qr.get("ticket"));
        assertFalse(stored(USER));
    }
    @Test void anotherAccountIsRefusedButRememberedForTheSameOwner() {
        scan(USER); String before = logins.find(USER).orElseThrow().id();
        time.at += 70_000; service.check(USER); int done = service.completions(USER).size(); assertEquals(1, done);
        mid = "300003";
        for (int i = 0; i < 2; i++) {
            var refused = assertThrows(IllegalStateException.class, () -> scan(USER));
            assertTrue(refused.getMessage().contains("100001") && !refused.getMessage().contains("300003"), refused.getMessage());
            service.reset(USER); // 解绑后再换也不行
        }
        assertFalse(vault.rows.toString().contains("pending-" + USER)); assertFalse(stored(USER));
        assertEquals(UidRegistry.SWITCH, uids.find("300003").orElseThrow().method()); assertEquals(List.of(USER), uids.find("300003").orElseThrow().owners());
        assertEquals("100001", service.account(USER).orElseThrow().mid(), "玩家看到的还是原来的号");
        assertEquals(1, ((List<?>) service.status(USER).get("accounts")).size());
        assertThrows(IllegalStateException.class, () -> scan("77"), "被拒的号不能拿去给另一个官网账号用");
        assertTrue(new UidRegistry(docs).lockedOut(USER, "300003"), "重启后仍然有效");
        mid = "100001"; assertEquals(true, scan(USER).get("saved")); assertEquals(done, service.completions(USER).size()); assertNotEquals(before, logins.find(USER).orElseThrow().id());
    }
    @Test void refusedSwitchKeepsTheCurrentLogin() {
        scan(USER); String before = logins.find(USER).orElseThrow().id(); mid = "300003";
        assertThrows(IllegalStateException.class, () -> scan(USER));
        assertEquals(before, logins.find(USER).orElseThrow().id()); assertEquals("100001", logins.find(USER).orElseThrow().mid());
    }
    @Test void administratorReleaseAllowsTheSwitch() {
        scan(USER); mid = "300003"; assertThrows(IllegalStateException.class, () -> scan(USER));
        service.adminRelease("100001", USER, "1", "玩家换号");
        assertEquals(true, scan(USER).get("saved")); assertEquals("scan", uids.find("300003").orElseThrow().method());
        assertEquals("300003", service.account(USER).orElseThrow().mid());
        mid = "100001"; assertThrows(IllegalStateException.class, () -> scan(USER), "换完以后又锁在新号上");
    }
    @Test void adminActionsRevokeSavedLogins() {
        scan(USER); service.adminRelease("100001", USER, "1", "测试"); assertFalse(stored(USER));
        scan(USER); service.confirm(USER); assertEquals(1, vault.rows.keySet().stream().filter(name -> name.startsWith("login-1") || name.startsWith("binding-") || name.equals("login-" + USER)).count(), "正式绑定不再另存一份");
        service.adminUnbind(USER, "1", "测试"); assertFalse(stored(USER));
        scan(USER); assertThrows(IllegalArgumentException.class, () -> service.adminClearLogins("1", " ")); vault.key = key(3);
        assertEquals(1, service.adminClearLogins("1", "更换密钥")); assertFalse(stored(USER)); assertEquals("rescan", auto(V1)); assertEquals(LoginStore.Key.READY, logins.key());
        scan(USER); assertTrue(stored(USER));
    }
    @Test void oldPagesWithoutTheNewConsentStayTemporary() {
        var qr = service.startQr(USER, true, false); time.at += 4000; service.pollQr(USER, (String) qr.get("ticket"));
        assertFalse(stored(USER)); assertTrue(service.scanActive(USER)); time.at += 31 * 60_000; assertFalse(service.scanActive(USER));
    }
    @Test void lostSuccessResponseCanBePolledAgain() {
        time.at += 70_000; String ticket = (String) service.startQr(USER, true, true).get("ticket"); time.at += 4000; service.pollQr(USER, ticket);
        assertEquals("success", service.pollQr(USER, ticket).get("status")); assertThrows(IllegalArgumentException.class, () -> service.pollQr("77", ticket));
    }

    @Test void riskControlStopsTheWholeQueueAndNetworkErrorsRetryLater() {
        scan(USER); mid = "200002"; scan("77");
        auto(V1); service.autoCheck("77", List.of(V1)); upstream = new BiliFailure("upstream_risk", 429, "冷却", 1800);
        service.auto().runNext(); assertFalse(service.auto().runNext(), "其余排队的人不再请求"); assertEquals(1, asked.size());
        assertEquals("queued", auto(V1), "冷却过后进服可以马上重查"); assertTrue(stored(USER));
        upstream = new BiliFailure(BiliFailure.UNREACHABLE, 502, "网络", 0); service.auto().runNext(); assertEquals("", auto(V1)); time.at += 601_000; assertEquals("queued", auto(V1));
    }
    @Test void queueIsPerPlayerAndBounded() {
        scan(USER); for (int i = 0; i < 50; i++) auto(V1);
        assertEquals(1, service.autoState().get("waiting"));
        for (int i = 0; i < 600; i++) { mid = String.valueOf(500_000 + i); String user = String.valueOf(1000 + i); logins.save(user, new BiliGateway.Session(mid, "n", SESS, BUVID), "t"); service.autoCheck(user, List.of(V1)); }
        assertEquals(500, service.autoState().get("waiting"));
        settings.update(Map.of("autoCheckEnabled", false)); assertEquals("", auto(V1)); assertFalse(service.auto().runNext());
    }
    /** 后台线程按间隔逐个处理：用真实时钟跑三个人，两秒间隔至少要四秒。 */
    @Test void workerSpacesRequests() throws Exception {
        settings.update(Map.of("autoCheckGapSeconds", 2)); var at = new CopyOnWriteArrayList<Long>();
        var real = java.time.Clock.systemUTC(); var store = new LoginStore(docs, vault, json, real); during = () -> at.add(System.nanoTime());
        var live = new TripleService(docs, settings, gateway, new BindingRepository(docs, vault), new SessionVault(vault, json), real, uids, media, store);
        for (String user : List.of("1", "2", "3")) { uids.claim("60000" + user, user, "n", "", "scan", real.millis()); store.save(user, new BiliGateway.Session("60000" + user, "n", SESS, BUVID), "t"); live.autoCheck(user, List.of(V1)); }
        try (var checker = live.auto()) { checker.start(); long end = System.nanoTime() + 20_000_000_000L; while (at.size() < 3 && System.nanoTime() < end) Thread.sleep(50); }
        assertEquals(3, at.size()); for (int i = 1; i < 3; i++) assertTrue(at.get(i) - at.get(i - 1) >= 1_900_000_000L);
    }

    @Test void credentialsNeverAppearInLogsResponsesOrTheDatabase() throws Exception {
        var captured = new ByteArrayOutputStream(); var out = System.out; var err = System.err; var stream = new PrintStream(captured, true, StandardCharsets.UTF_8);
        var root = java.util.logging.Logger.getLogger(""); var handler = new java.util.logging.StreamHandler(stream, new java.util.logging.SimpleFormatter()); handler.setLevel(java.util.logging.Level.ALL); root.addHandler(handler);
        var seen = new StringBuilder();
        try {
            System.setOut(stream); System.setErr(stream);
            seen.append(json.writeValueAsString(scan(USER))); time.at += 11_000; seen.append(json.writeValueAsString(service.check(USER)));
            time.at += 5 * 3_600_000L; auto(V1, V2); service.auto().runNext(); service.confirm(USER);
            for (Object view : List.of(service.status(USER), service.meta(), service.adminBindings(1, 20, ""), service.adminUids(1, 20, "", false), service.autoState(), service.completions(USER), service.savedLogin(USER).orElseThrow(), service.account(USER).orElseThrow(), logins.find(USER).orElseThrow()))
                seen.append(json.writeValueAsString(view)).append(view);
            for (String kind : List.of("expired", BiliFailure.UNREACHABLE, "upstream_risk")) { scan(USER); upstream = new BiliFailure(kind, 500, "x", 0); time.at += 11_000; try { service.check(USER); } catch (RuntimeException e) { seen.append(e); } time.at += 5 * 3_600_000L; auto(V1); service.auto().runNext(); upstream = null; }
            scan(USER); vault.rows.get("login-" + USER).data()[0] ^= 1; try { service.check(USER); } catch (RuntimeException e) { var text = new StringWriter(); e.printStackTrace(new PrintWriter(text)); seen.append(text); }
            seen.append(new BiliGateway.Session(mid, "n", SESS, BUVID)).append(gateway.generateQr()).append(gateway.pollQr("", "")).append(new SessionVault.Pending("t", "SECRETQRKEY", "u", "SECRETQRCOOKIE", 0, 0, new BiliGateway.Session(mid, "n", SESS, BUVID), 0, true));
        } finally { System.setOut(out); System.setErr(err); handler.flush(); root.removeHandler(handler); }
        for (String where : List.of(captured.toString(StandardCharsets.UTF_8), seen.toString(), docs.values.toString(), json.writeValueAsString(docs.values))) assertFalse(where.contains("SECRET"), () -> where.replaceAll("(?s).*(.{80}SECRET.{10}).*", "$1"));
    }
}
