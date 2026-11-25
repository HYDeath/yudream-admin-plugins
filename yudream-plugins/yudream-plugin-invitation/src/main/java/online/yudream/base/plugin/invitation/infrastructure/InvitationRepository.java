package online.yudream.base.plugin.invitation.infrastructure;
import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;
import java.util.*;
public final class InvitationRepository {private final PluginDocumentStore d; public InvitationRepository(PluginDocumentStore d){this.d=d;} public Optional<Map<String,Object>> find(String id){return d.findById("invitation_relations",id);} public List<Map<String,Object>> all(){List<Map<String,Object>>r=new ArrayList<>();for(int p=1;;p++){var b=d.findAll("invitation_relations",p,100);if(b.isEmpty())break;r.addAll(b);if(b.size()<100)break;}return r;} public void save(String id,Map<String,Object>x){d.save("invitation_relations",id,x);}}
