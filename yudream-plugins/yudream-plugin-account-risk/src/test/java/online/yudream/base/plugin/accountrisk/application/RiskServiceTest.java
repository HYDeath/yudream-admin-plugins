package online.yudream.base.plugin.accountrisk.application;

import online.yudream.base.plugin.accountrisk.infrastructure.RiskRepository;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RiskServiceTest {
    private static final class Documents implements PluginDocumentStore {
        private final Map<String, Map<String, Object>> values = new HashMap<>();
        public Map<String,Object> save(String c,String i,Map<String,Object>d){var x=new LinkedHashMap<>(d);x.put("id",i);values.put(c+":"+i,x);return x;}
        public Optional<Map<String,Object>> findById(String c,String i){return Optional.ofNullable(values.get(c+":"+i));}
        public List<Map<String,Object>> findAll(String c,int p,int s){return values.entrySet().stream().filter(e->e.getKey().startsWith(c+":" )).map(Map.Entry::getValue).toList();}
        public List<Map<String,Object>> findByField(String c,String f,Object v,int p,int s){return findAll(c,p,s).stream().filter(x->Objects.equals(x.get(f),v)).toList();}
        public long count(String c){return findAll(c,1,1000).size();}
        public void delete(String c,String i){values.remove(c+":"+i);}
        public boolean updateIfFieldAtMost(String c,String i,String f,long m,Map<String,Object>d){return false;}
    }
    @Test void sharedSignalsRequireReview(){
        var service=new RiskService(new RiskRepository(new Documents()));
        var decision=service.assess("123",Map.of("sharedQq",true,"newAccount",true));
        assertEquals("REVIEW",decision.status()); assertEquals(35,decision.score());
    }
    @Test void manualBlockSurvivesReassessment(){
        var service=new RiskService(new RiskRepository(new Documents()));
        service.mark("123","BLOCKED","manual","9");
        assertEquals("BLOCKED",service.assess("123",Map.of()).status());
    }
}
