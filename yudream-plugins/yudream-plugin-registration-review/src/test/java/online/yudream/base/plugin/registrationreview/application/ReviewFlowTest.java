package online.yudream.base.plugin.registrationreview.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.util.*;
import online.yudream.base.plugin.bilibilitriple.api.BilibiliTripleApi;
import online.yudream.base.plugin.questionbank.api.QuestionBankApi;
import online.yudream.base.plugin.registrationreview.domain.*;
import online.yudream.base.plugin.registrationreview.infrastructure.*;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic in-process API contracts only, not a real user or upstream service. */
class ReviewFlowTest {
    final Map<String,Map<String,Object>> data = new HashMap<>();
    final PluginDocumentStore docs=(PluginDocumentStore)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{PluginDocumentStore.class},(p,m,a)->switch(m.getName()){
        case "save" -> {var copy=new LinkedHashMap<>((Map<String,Object>)a[2]);copy.put("id",a[1]);data.put(a[0]+":"+a[1],copy);yield copy;}
        case "findById" -> Optional.ofNullable(data.get(a[0]+":"+a[1]));
        case "findAll" -> data.entrySet().stream().filter(e->e.getKey().startsWith(a[0]+":")).map(Map.Entry::getValue).skip(((int)a[1]-1L)*(int)a[2]).limit((int)a[2]).toList();
        default -> throw new UnsupportedOperationException(m.getName());
    });
    boolean finished=false;
    final QuestionBankApi quiz=new QuestionBankApi(){
        public QuestionBankAttempt attempt(String userId,QuestionBankDrawRule rule){return new QuestionBankAttempt("synthetic-session",5,System.currentTimeMillis());}
        public Optional<QuestionBankResult> result(String userId,String sessionId){return Optional.of(new QuestionBankResult(sessionId,finished?"FINISHED":"ONGOING",5,finished?5:0,false,0));}
        public List<QuestionBankCategoryOption> categories(){return List.of();}
    };
    java.util.function.Function<String, Optional<BilibiliTripleApi.Evidence>> proof = userId -> {
        // 核验发生在过去：BilibiliLocator 先取 now 再查证据，verifiedAt=now 会在毫秒跳变时被判为“未来”。
        long now = System.currentTimeMillis();
        return Optional.of(new BilibiliTripleApi.Evidence(userId, "100001", "BV1TEST00001", now - 1000, now + 60000));
    };
    final BilibiliTripleApi bili=new BilibiliTripleApi(){
        public boolean enabled(){return true;}
        public Optional<Evidence> evidence(String userId){return proof.apply(userId);}
    };
    PluginContext context=(PluginContext)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{PluginContext.class},(p,m,a)->switch(m.getName()){
        case "dependencyAvailable" -> true;
        case "service" -> Optional.of(a[0].equals("questionbank")?quiz:bili);
        default -> throw new UnsupportedOperationException(m.getName());
    });
    ReviewService service(String mode){
        SettingsService settings=new SettingsService(docs,new JsonSupport(new ObjectMapper()));
        settings.update(Map.of("mode",mode,"drawCount",5,"cooldownSeconds",0));
        return new ReviewService(context,new ReviewApplicationRepository(docs),settings);
    }
    @Test void quizWorkflowRetainsOriginalPassingPolicy(){
        var reviews=service("quiz");var started=reviews.start("42","Synthetic User");
        assertEquals(ReviewStatus.QUESTIONNAIRE_ONGOING,started.status());
        finished=true;var passed=reviews.refreshMine("42",started.id());
        assertEquals(ReviewStatus.PASSED,passed.status());assertEquals(80,passed.passingPercent());
        assertEquals(ReviewStatus.APPROVED,reviews.approve(started.id(),"99").status());
    }
    @Test void triplePathStoresServerEvidence(){
        var started=service("triple").start("42","Synthetic User","triple");
        assertEquals(ReviewStatus.PASSED,started.status());assertEquals("BV1TEST00001",started.tripleBvid());
        assertEquals("",started.questionBankSessionId());assertTrue(started.tripleVerifiedAt()>0);
    }
    @Test void combinedModeCreatesQuizAfterRecordingTriple(){
        var started=service("triple_quiz").start("42","Synthetic User");
        assertEquals(ReviewStatus.QUESTIONNAIRE_ONGOING,started.status());
        assertEquals("100001",started.tripleMid());assertEquals("synthetic-session",started.questionBankSessionId());
    }
    @Test void bothModeSupportsEitherPath(){
        var started=service("both").start("42","Synthetic User","triple");
        assertEquals("triple",started.mode());assertEquals(ReviewStatus.PASSED,started.status());
    }
    @Test void evidenceAndPassingSnapshotRoundTrip(){
        var started=service("triple_quiz").start("42","Synthetic User");
        var loaded=ReviewApplication.fromDoc(started.id(),started.toDoc());assertEquals(started,loaded);
    }
    @Test void approvalOutranksALaterOngoingApplication(){
        var reviews=service("quiz");var first=reviews.start("42","Synthetic User");
        finished=true;reviews.refreshMine("42",first.id());reviews.approve(first.id(),"99");
        assertEquals(ReviewStatus.QUESTIONNAIRE_ONGOING,reviews.start("42","Synthetic User").status());
        var admission=reviews.admission("42").orElseThrow();
        assertEquals("approved",admission.status());assertTrue(admission.approved());assertTrue(admission.passed());
    }
    @Test void subsequentDecisionSupersedesHistoricalApproval() {
        var reviews = service("triple");
        var first = reviews.start("42", "Synthetic", "triple");
        reviews.approve(first.id(), "99");
        var second = reviews.start("42", "Synthetic", "triple");
        reviews.reject(second.id(), "99", "人工复核未通过");
        assertEquals("rejected", reviews.admission("42").orElseThrow().status());
        var third = reviews.start("42", "Synthetic", "triple");
        reviews.approve(third.id(), "99");
        assertTrue(reviews.admission("42").orElseThrow().approved());
    }
    @Test void invalidEvidenceDoesNotCreateAnApplication() {
        var reviews = service("triple");
        long now = System.currentTimeMillis();
        for (var value : List.of(Optional.<BilibiliTripleApi.Evidence>empty(),
                Optional.of(new BilibiliTripleApi.Evidence("42", "100001", "BV1TEST00001", now-1000, now)),
                Optional.of(new BilibiliTripleApi.Evidence("other", "100001", "BV1TEST00001", now, now+60000)))) {
            proof = id -> value;
            assertThrows(IllegalStateException.class, () -> reviews.start("42", "Synthetic", "triple"));
            assertTrue(reviews.admission("42").isEmpty());
        }
    }

    @Test void automaticApprovalUsesVerifiedResultsAndPreservesManualRejection() {
        var reviews = service("quiz");
        new SettingsService(docs,new JsonSupport(new ObjectMapper())).update(Map.of("autoApprove",true));
        var rejected = reviews.start("42", "Returning");
        reviews.reject(rejected.id(),"99","人工复核");
        var second = reviews.start("42","Returning");
        var fresh = reviews.start("43","Newcomer");
        assertFalse(reviews.admission("43").orElseThrow().approved());
        finished=true;
        assertEquals(ReviewStatus.APPROVED,reviews.refreshMine("43",fresh.id()).status());
        assertEquals(ReviewStatus.PASSED,reviews.refreshMine("42",second.id()).status());
        assertFalse(reviews.admission("42").orElseThrow().approved());
        reviews=service("triple");
        assertEquals(ReviewStatus.APPROVED,reviews.start("44","Newcomer","triple").status());
    }

    @Test void adminCanRevokeApprovalAndRestoreIt() {
        var reviews = service("triple");
        var app = reviews.start("42", "Synthetic", "triple");
        reviews.approve(app.id(), "99");
        assertTrue(reviews.admission("42").orElseThrow().approved());
        var revoked = reviews.revoke(app.id(), "99", "身份信息不一致");
        assertEquals(ReviewStatus.REJECTED, revoked.status());
        assertEquals("审核已撤销：身份信息不一致", revoked.message());
        var admission = reviews.admission("42").orElseThrow();
        assertEquals("rejected", admission.status());assertFalse(admission.approved());assertFalse(admission.passed());
        var ex = assertThrows(IllegalStateException.class, () -> reviews.revoke(app.id(), "99", "again"));
        assertEquals("该申请已经处理过", ex.getMessage());
        assertThrows(IllegalStateException.class, () -> reviews.reject(app.id(), "99", "again"));
        assertEquals(ReviewStatus.APPROVED, reviews.approve(app.id(), "99").status());
        assertTrue(reviews.admission("42").orElseThrow().approved());
        // 旧接口：对已通过申请调 reject 等价于撤销
        var viaReject = reviews.reject(app.id(), "99", "");
        assertEquals("审核已撤销：管理员撤销了此前的通过结论", viaReject.message());
        assertFalse(reviews.admission("42").orElseThrow().approved());
    }

    @Test void plainRejectionCannotBeApprovedOrRevoked() {
        var reviews = service("triple");
        var app = reviews.start("42", "Synthetic", "triple");
        reviews.reject(app.id(), "99", "人工复核");
        assertThrows(IllegalStateException.class, () -> reviews.approve(app.id(), "99"));
        assertThrows(IllegalStateException.class, () -> reviews.revoke(app.id(), "99", "x"));
        var passed = service("triple").start("43", "Synthetic", "triple");
        var ex = assertThrows(IllegalStateException.class, () -> reviews.revoke(passed.id(), "99", "x"));
        assertEquals("只能撤销已通过的申请", ex.getMessage());
    }
}
