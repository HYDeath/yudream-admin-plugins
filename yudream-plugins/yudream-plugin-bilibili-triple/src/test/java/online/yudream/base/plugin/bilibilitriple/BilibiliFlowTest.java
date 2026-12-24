package online.yudream.base.plugin.bilibilitriple;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.application.*;
import online.yudream.base.plugin.bilibilitriple.infrastructure.*;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Isolated synthetic sessions only. Never contacts Bilibili or real accounts. */
class BilibiliFlowTest {
    static class Documents implements PluginDocumentStore {
        final Map<String, Map<String,Object>> values = new HashMap<>();
        public synchronized Map<String,Object> save(String c, String id, Map<String,Object> d) { Map<String,Object> v = new LinkedHashMap<>(d); v.put("id",id); values.put(c+":"+id,v); return v; }
        public synchronized Optional<Map<String,Object>> findById(String c,String id) { return Optional.ofNullable(values.get(c+":"+id)); }
        public List<Map<String,Object>> findAll(String c,int p,int s) { return values.entrySet().stream().filter(e->e.getKey().startsWith(c+":")).map(Map.Entry::getValue).skip((long)(p-1)*s).limit(s).toList(); }
        public List<Map<String,Object>> findByField(String c,String f,Object v,int p,int s) { return findAll(c,1,Integer.MAX_VALUE).stream().filter(d->Objects.equals(d.get(f),v)).skip((long)(p-1)*s).limit(s).toList(); }
        public long count(String c) { return findAll(c,1,Integer.MAX_VALUE).size(); }
        public synchronized void delete(String c,String id) { values.remove(c+":"+id); }
        public synchronized boolean updateIfFieldAtMost(String c,String id,String f,long max,Map<String,Object>d) { var old=values.get(c+":"+id); if(old==null||((Number)old.getOrDefault(f,Long.MAX_VALUE)).longValue()>max)return false;save(c,id,d);return true; }
    }
    static class Secrets implements PluginSecretStore {
        final Map<String,byte[]> values = new HashMap<>();
        public void put(String k,byte[] b){values.put(k,b.clone());}
        public Optional<byte[]> get(String k){return Optional.ofNullable(values.get(k)).map(byte[]::clone);}
        public boolean delete(String k){return values.remove(k)!=null;}
    }
    static class Time extends Clock {
        long at=1_800_000_000_000L;
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId z){return this;}
        public Instant instant(){return Instant.ofEpochMilli(at);}
    }
    Documents docs; Secrets secrets; Time time; SettingsService settings; BindingRepository bindings; TripleService service; UidRegistry uids; MediaCache media; BiliGateway gateway; boolean done=true, imageDown=false, partial=false; int calls=0;
    @AfterEach void close() { media.close(); }
    @BeforeEach void setup() {
        docs=new Documents();secrets=new Secrets();time=new Time();var json=new ObjectMapper();
        settings=new SettingsService(docs,new JsonSupport(json));
        settings.update(Map.of("bvids",List.of("BV1TEST00001")));
        bindings=new BindingRepository(docs,secrets);
        gateway=new BiliGateway(){
            public Face face(Session session){return new Face("补齐昵称","https://i0.hdslb.com/bfs/face/b.jpg");}
            public List<Comment> recentComments(String bvid, long from) {
                return List.of(new Comment("124", "999999", comment, time.millis()/1000 + 5), new Comment("123", "100001", comment, time.millis()/1000, "评论昵称", "//i0.hdslb.com/bfs/face/a.jpg"));
            }
            public Qr generateQr(){return new Qr("https://passport.bilibili.com/synthetic", "synthetic-key", "synthetic-cookie", time.millis()+180000);}
            public Login pollQr(String k,String c){return new Login("success","synthetic confirmation",new Session("100001","Synthetic User","synthetic-session","synthetic-buvid"), "https://i0.hdslb.com/bfs/face/a.jpg");}
            public Info info(String bvid){calls++;return new Info("视频标题","某位 UP","http://i1.hdslb.com/bfs/archive/c.jpg");}
            public Image image(String url){if(imageDown)throw new IllegalStateException();return new Image("image/jpeg",new byte[]{1,2,3});}
            public List<Video> checkTriples(Session s,List<String>b,int n){if(partial)return b.stream().map(v->new Video(v,true,v.endsWith("2")?0:n,true,!v.endsWith("2"))).toList();return List.of(new Video(b.getFirst(),true,done?n:0,true,done));}
        };
        service=new TripleService(docs,settings,gateway,bindings,new SessionVault(secrets,json),time,uids=new UidRegistry(docs),media=new MediaCache(docs,gateway,time),new LoginStore(docs,secrets,json,time));
    }
    String comment = "";
    @Test void commentsAreOptInScopedAndDoNotBind() {
        assertThrows(IllegalStateException.class, () -> service.startComment("42"));
        settings.update(Map.of("commentEnabled", true));
        comment = (String) service.startComment("42").get("phrase");
        service.startComment("43");
        assertEquals(false, service.checkComment("43").get("completed"));
        assertTrue(service.evidence("43").isEmpty());
        assertEquals(true, service.checkComment("42").get("completed"));
        assertTrue(bindings.find("42").isEmpty());
        assertTrue(service.evidence("42").isPresent());
        assertEquals("comment", service.status("42").get("method"));
        assertThrows(IllegalArgumentException.class, () -> service.checkComment("42"));
        settings.update(Map.of("commentEnabled", false));
        assertTrue(service.evidence("42").isEmpty());
    }
    @Test void expiredChallengeCannotBeUsed() {
        settings.update(Map.of("commentEnabled", true));
        comment = (String) service.startComment("42").get("phrase");
        time.at += 86400000;
        assertThrows(IllegalArgumentException.class, () -> service.checkComment("42"));
    }
    void scan() {
        time.at+=70_000;
        String ticket=(String)service.startQr("42",true,false).get("ticket");
        time.at+=4000;
        assertEquals("success",service.pollQr("42",ticket).get("status"));
    }
    @Test void scanIsTemporaryAndExplicitConfirmationBinds() {
        scan();assertFalse(bindings.find("42").isPresent());
        service.confirm("42");assertEquals("100001",bindings.find("42").orElseThrow().mid());
        assertTrue(secrets.values.keySet().stream().noneMatch(name -> name.startsWith("binding-")), "正式绑定只记归属，不存凭证");
        assertFalse(docs.values.toString().contains("synthetic-session"));
    }
    @Test void readOnlyCheckProducesExpiringEvidence() {
        scan();time.at+=11000;
        assertEquals(true,service.check("42").get("completed"));
        assertEquals("BV1TEST00001",service.evidence("42").orElseThrow().bvid());
        time.at+=301000;assertTrue(service.evidence("42").isEmpty());
    }
    @Test void checkFillsMissingProfileAndAccountStaysAfterSessionExpires() {
        scan();
        uids.release("100001","42",time.millis());docs.values.keySet().removeIf(k->k.startsWith("uid_registry:"));
        uids=new UidRegistry(docs);uids.restore("100001","42","","review",1);
        service=new TripleService(docs,settings,gateway,bindings,new SessionVault(secrets,new ObjectMapper()),time,uids,media,new LoginStore(docs,secrets,new ObjectMapper(),time));
        time.at+=11000;service.check("42");
        assertEquals("补齐昵称",uids.find("100001").orElseThrow().name());
        assertTrue(uids.find("100001").orElseThrow().face().endsWith("/b.jpg"));
        time.at+=31*60000;
        var status=service.status("42");
        assertFalse(status.containsKey("candidate"));
        var account=(Map<?,?>)((List<?>)status.get("accounts")).getFirst();
        assertEquals("100001",account.get("mid"));assertEquals("补齐昵称",account.get("name"));assertFalse(String.valueOf(account.get("avatar")).isBlank());
    }
    @Test void policyChangesInvalidatePreviousResult() {
        scan();time.at+=11000;service.check("42");
        settings.update(Map.of("coinsRequired",2));assertTrue(service.evidence("42").isEmpty());
    }
    @Test void activeQrRemainsAvailableDuringStatusRefresh() {
        String ticket=(String)service.startQr("42",true,false).get("ticket");
        service.status("42");time.at+=4000;
        assertEquals("success",service.pollQr("42",ticket).get("status"));
    }
    @Test void temporarySessionExpires() {
        scan();time.at+=31*60000;assertFalse(service.status("42").containsKey("candidate"));
    }
    @Test void resetKeepsPermanentBindingAndClearsTemporaryState() {
        scan();service.confirm("42");service.reset("42");
        assertEquals(true,service.status("42").get("bound"));assertTrue(service.evidence("42").isEmpty());
    }
    @Test void settingsSurviveReload() {
        settings.update(Map.of("coinsRequired",2,"pollIntervalSeconds",4));
        var loaded=new SettingsService(docs,new JsonSupport(new ObjectMapper()));
        assertEquals(2,loaded.coinsRequired());assertEquals(4,loaded.number("pollIntervalSeconds"));
    }
    @Test void consentIsRequiredBeforeExternalRequest() {
        assertThrows(IllegalArgumentException.class, () -> service.startQr("42",false,false));
        assertTrue(secrets.values.isEmpty());
    }
    @Test void qrTicketCannotBeUsedByAnotherUser() {
        String ticket = (String) service.startQr("42",true,false).get("ticket");
        time.at += 4000;
        assertThrows(IllegalArgumentException.class, () -> service.pollQr("43", ticket));
        assertThrows(IllegalArgumentException.class, () -> service.pollQr("42", "wrong-ticket"));
    }
    @Test void permanentUidCannotBeClaimedByTwoUsers() {
        scan(); service.confirm("42");
        assertThrows(IllegalStateException.class, () -> bindings.confirm("43", new BiliGateway.Session("100001", "Other", "fake", ""), time.millis()));
        assertEquals(1, bindings.all().size());
    }
    @Test void repeatActionIsRateLimited() {
        service.startQr("42",true,false);
        var failure = assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, () -> service.startQr("42",true,false));
        assertEquals(429, failure.status()); assertTrue(failure.retry() > 0);
    }
    @Test void upstreamCooldownPersistsAndDoubles() {
        var guard = new online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard(docs, settings, time);
        var first = assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, guard::risk);
        assertEquals(1800, first.retry());
        var reloaded = new online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard(docs, settings, time);
        assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, () -> reloaded.execute(() -> "not called"));
        time.at += 1801000;
        assertEquals("resumed", reloaded.execute(() -> "resumed"));
        var next = assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, reloaded::risk);
        assertEquals(3600, next.retry());
    }
    @Test void invalidSettingsDoNotPartiallySave() {
        assertThrows(IllegalArgumentException.class, () -> settings.update(Map.of("coinsRequired", 2, "bvids", List.of("bad"))));
        assertEquals(1, settings.coinsRequired());
    }
    @Test void bindingListingUsesPageSize() {
        scan();service.confirm("42");
        assertEquals(1,service.adminBindings(1,1,"").get("total"));
        assertEquals(List.of(),service.adminBindings(2,1,"").get("records"));
    }

    // ---------- UID 永久登记 ----------
    void refuses(String userId) {
        time.at+=70_000;
        String ticket=(String)service.startQr(userId,true,false).get("ticket"); time.at+=4000;
        var error=assertThrows(IllegalStateException.class,()->service.pollQr(userId,ticket));
        assertFalse(error.getMessage().contains("42"),"不透露是哪个账号");
        assertFalse(service.status(userId).containsKey("candidate"));
    }
    @Test void scannedUidIsKeptEvenWhenTripleIsNotDoneAndSurvivesEverything() {
        done=false; scan(); time.at+=11000;
        assertEquals(false,service.check("42").get("completed"));
        refuses("43");
        service.reset("42"); time.at+=400L*24*3600_000L;
        refuses("43");
        scan(); service.confirm("42"); service.adminUnbind("42","1","测试");
        refuses("43");
        assertEquals(List.of("42"),new UidRegistry(docs).find("100001").orElseThrow().owners(),"重启后仍在");
        scan(); assertFalse(docs.values.toString().contains("synthetic-session"));
    }
    @Test void commentUidIsKeptWithNameAndTheEarliestCommentCounts() {
        settings.update(Map.of("commentEnabled",true));
        comment=(String)service.startComment("42").get("phrase");
        service.checkComment("42");
        assertEquals("评论昵称",uids.find("100001").orElseThrow().name());
        assertTrue(uids.find("999999").isEmpty(),"照抄口令的人不会被登记");
        refuses("43");
    }
    @Test void commentFromAnotherAccountIsRefusedAndRemembered() {
        settings.update(Map.of("commentEnabled",true)); uids.restore("555","42","旧号","review",1);
        comment=(String)service.startComment("42").get("phrase");
        assertTrue(assertThrows(IllegalStateException.class,()->service.checkComment("42")).getMessage().contains("555"));
        assertEquals(UidRegistry.SWITCH,uids.find("100001").orElseThrow().method()); assertTrue(service.evidence("42").isEmpty());
        refuses("43");
    }
    @Test void releaseNeedsAReasonAndIsNotUndoneByOldRecords() {
        scan(); service.confirm("42");
        assertThrows(IllegalStateException.class,()->service.adminRelease("100001","42","1","理由"),"先解绑");
        docs.save("comment_receipts","9",Map.of("userId","42","mid","100001"));
        service.adminUnbind("42","1","测试");
        assertThrows(IllegalArgumentException.class,()->service.adminRelease("100001","42","1"," "));
        time.at+=1000;
        service.adminRelease("100001","42","1","换号");
        assertTrue(docs.values.toString().contains("uid_released"));
        service.backfill(); service.importVerified("42","100001",time.at-5000);
        assertTrue(uids.find("100001").isEmpty());
        time.at+=70_000; String ticket=(String)service.startQr("43",true,false).get("ticket"); time.at+=4000;
        assertEquals("success",service.pollQr("43",ticket).get("status"));
    }
    @Test void backfillKeepsConflictsForTheAdministrator() {
        docs.save("comment_receipts","1",Map.of("userId","42","mid","100001","bvid","BV1TEST00001"));
        docs.save("proofs","43",Map.of("userId","43","mid","100001","bvid","BV1TEST00001","policy",settings.policyKey(),"verifiedAt",time.at,"expiresAt",time.at+60000));
        assertEquals(1L,service.backfill().get("conflicts"));
        service.backfill();
        assertEquals(Set.of("42","43"),Set.copyOf(uids.find("100001").orElseThrow().owners()));
        assertTrue(service.evidence("43").isPresent(),"已有结果不受影响");
        assertEquals(1,service.adminUids(1,20,"100001",true).get("total"));
        assertTrue(service.profile("100001").orElseThrow().conflict());
    }
    @Test void onlyOneOfManyConcurrentClaimsWins() throws Exception {
        var won=new java.util.concurrent.atomic.AtomicInteger(); var pool=java.util.concurrent.Executors.newFixedThreadPool(16);
        var other=new UidRegistry(docs);
        for(int i=0;i<64;i++){String user="u"+i;var registry=i%2==0?uids:other;pool.submit(()->{try{registry.claim("777",user,"","","scan",1);won.incrementAndGet();}catch(IllegalStateException ignored){}});}
        pool.shutdown(); assertTrue(pool.awaitTermination(20,java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1,won.get());
    }
    // ---------- 封面与头像 ----------
    @Test void videosAreCachedAndFallBackToTheNumber() {
        var video=service.videos().getFirst();
        assertEquals("视频标题",video.get("title")); assertEquals("data:image/jpeg;base64,AQID",video.get("cover"));
        service.videos(); assertEquals(1,calls);
        docs.delete("video_info","BV1TEST00001"); imageDown=true; docs.values.keySet().removeIf(key->key.startsWith("media:"));
        var plain=new MediaCache(docs,new BiliGateway(){
            public List<Comment> recentComments(String b,long f){return List.of();} public Qr generateQr(){return null;} public Login pollQr(String k,String c){return null;}
            public List<Video> checkTriples(Session a,List<String> b,int c){return List.of();}
        },time).videos(List.of("BV1TEST00001")).getFirst();
        assertEquals("",plain.get("title")); assertEquals("",plain.get("cover")); assertEquals("BV1TEST00001",plain.get("bvid"));
    }
    @Test void adminVideoInfoWinsAndSkipsUpstream() {
        assertThrows(IllegalArgumentException.class, () -> service.saveVideo("BV1other0001", "x", "", ""));
        assertThrows(IllegalArgumentException.class, () -> service.saveVideo("BV1TEST00001", "x", "", "https://example.com/a.jpg"));
        assertThrows(IllegalArgumentException.class, () -> service.saveVideo("BV1TEST00001", "x", "", "data:image/svg+xml;base64,AAAA"));
        assertThrows(IllegalArgumentException.class, () -> service.saveVideo("BV1TEST00001", "x", "", "data:image/png;base64,AAAA"));
        String png = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0});
        service.saveVideo("BV1TEST00001", " 后台标题 ", "后台 UP", png);
        var video = service.videos().getFirst();
        assertEquals("后台标题", video.get("title")); assertEquals("后台 UP", video.get("owner")); assertEquals(png, video.get("cover"));
        assertEquals(0, calls, "后台填好后不再请求 B 站");
        service.saveVideo("BV1TEST00001", "只改标题", "", "");
        video = service.videos().getFirst();
        assertEquals("只改标题", video.get("title")); assertEquals("某位 UP", video.get("owner")); assertEquals("data:image/jpeg;base64,AQID", video.get("cover"));
        service.saveVideo("BV1TEST00001", "", "", "");
        assertEquals("视频标题", service.videos().getFirst().get("title"));
    }
    @Test void quietPeriodRestartsTheCooldownLadder() {
        var guard = new online.yudream.base.plugin.bilibilitriple.risk.UpstreamGuard(docs, settings, time);
        assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, guard::risk);
        time.at += (1800 + 21600 + 1) * 1000L;
        assertEquals(1800, assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, guard::risk).retry());
    }
    @Test void everyCompletedVideoIsRecordedForRewards() {
        settings.update(Map.of("bvids", List.of("BV1TEST00001", "BV1TEST00002", "BV1TEST00003")));
        partial = true; scan(); time.at += 11000;
        assertEquals(true, service.check("42").get("completed"));
        assertEquals(Set.of("BV1TEST00001", "BV1TEST00003"), Set.copyOf(service.completions("42").stream().map(done -> done.bvid()).toList()));
        assertEquals(2, service.recentCompletions(time.millis() - 1000).size());
        assertTrue(service.recentCompletions(time.millis() + 1).isEmpty());
        long first = service.completions("42").getFirst().verifiedAt();
        time.at += 70_000; service.check("42");
        assertEquals(2, service.completions("42").size());
        assertEquals(first, service.completions("42").getFirst().verifiedAt());
        time.at += 3_600_000;
        assertTrue(service.evidence("42").isEmpty());
        assertEquals(2, service.completions("42").size(), "核验凭据过期不影响领奖");
        service.adminRelease("100001", "42", "1", "synthetic");
        assertTrue(service.completions("42").isEmpty());
        assertFalse(docs.values.toString().contains("synthetic-session"));
    }
    @Test void unfinishedTripleOrCommentEarnsNothing() {
        done = false; scan(); time.at += 11000; service.check("42");
        assertTrue(service.completions("42").isEmpty());
        settings.update(Map.of("commentEnabled", true));
        comment = (String) service.startComment("43").get("phrase"); time.at += 70_000;
        assertTrue(service.completions("43").isEmpty());
    }
    @Test void gameScanIsRememberedUntilUnbound() {
        assertFalse(service.scanActive("42"));
        var scan = service.startScan("42"); String ticket = (String) scan.get("ticket"); time.at += 4000;
        assertEquals(10, scan.get("checkAfterSeconds"), "游戏端按这个时间等过冷却再检测");
        assertEquals("success", service.pollScan("42", ticket).get("status"));
        assertTrue(service.scanActive("42"));
        assertEquals("100001", service.account("42").orElseThrow().mid());
        time.at += 11000; service.verify("42");
        assertEquals(1, service.completions("42").size());
        time.at += 1_800_000; assertTrue(service.scanActive("42"), "游戏内扫码前已说明会保存，之后不用再扫");
        service.forgetLogin("42"); assertFalse(service.scanActive("42"));
    }
}
