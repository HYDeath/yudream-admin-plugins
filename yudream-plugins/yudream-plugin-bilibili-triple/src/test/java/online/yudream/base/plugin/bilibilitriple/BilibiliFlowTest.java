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
    Documents docs; Secrets secrets; Time time; SettingsService settings; BindingRepository bindings; TripleService service;
    @BeforeEach void setup() {
        docs=new Documents();secrets=new Secrets();time=new Time();var json=new ObjectMapper();
        settings=new SettingsService(docs,new JsonSupport(json));
        settings.update(Map.of("bvids",List.of("BV1TEST00001")));
        bindings=new BindingRepository(docs,secrets,json);
        BiliGateway gateway=new BiliGateway(){
            public List<Comment> recentComments(String bvid, long from) {
                return List.of(new Comment("123", "100001", comment, time.millis()/1000));
            }
            public Qr generateQr(){return new Qr("https://passport.bilibili.com/synthetic", "synthetic-key", "synthetic-cookie", time.millis()+180000);}
            public Login pollQr(String k,String c){return new Login("success","synthetic confirmation",new Session("100001","Synthetic User","synthetic-session","synthetic-csrf","synthetic-buvid"));}
            public List<Video> checkTriples(Session s,List<String>b,int n){return List.of(new Video(b.getFirst(),true,n,true,true));}
        };
        service=new TripleService(docs,settings,gateway,bindings,new SessionVault(secrets,json),time);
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
        String ticket=(String)service.startQr("42",true).get("ticket");
        time.at+=4000;
        assertEquals("success",service.pollQr("42",ticket).get("status"));
    }
    @Test void scanIsTemporaryAndExplicitConfirmationBinds() {
        scan();assertFalse(bindings.find("42").isPresent());
        service.confirm("42");assertEquals("100001",bindings.find("42").orElseThrow().mid());
        assertFalse(service.status("42").containsKey("candidate"));
        assertFalse(docs.values.toString().contains("synthetic-session"));
    }
    @Test void readOnlyCheckProducesExpiringEvidence() {
        scan();time.at+=11000;
        assertEquals(true,service.check("42").get("completed"));
        assertEquals("BV1TEST00001",service.evidence("42").orElseThrow().bvid());
        time.at+=301000;assertTrue(service.evidence("42").isEmpty());
    }
    @Test void policyChangesInvalidatePreviousResult() {
        scan();time.at+=11000;service.check("42");
        settings.update(Map.of("coinsRequired",2));assertTrue(service.evidence("42").isEmpty());
    }
    @Test void activeQrRemainsAvailableDuringStatusRefresh() {
        String ticket=(String)service.startQr("42",true).get("ticket");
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
        assertThrows(IllegalArgumentException.class, () -> service.startQr("42", false));
        assertTrue(secrets.values.isEmpty());
    }
    @Test void qrTicketCannotBeUsedByAnotherUser() {
        String ticket = (String) service.startQr("42", true).get("ticket");
        time.at += 4000;
        assertThrows(IllegalArgumentException.class, () -> service.pollQr("43", ticket));
        assertThrows(IllegalArgumentException.class, () -> service.pollQr("42", "wrong-ticket"));
    }
    @Test void permanentUidCannotBeClaimedByTwoUsers() {
        scan(); service.confirm("42");
        assertThrows(IllegalStateException.class, () -> bindings.confirm("43", new BiliGateway.Session("100001", "Other", "fake", "fake", ""), time.millis()));
        assertEquals(1, bindings.all().size());
    }
    @Test void repeatActionIsRateLimited() {
        service.startQr("42", true);
        var failure = assertThrows(online.yudream.base.plugin.bilibilitriple.risk.BiliFailure.class, () -> service.startQr("42", true));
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
}
