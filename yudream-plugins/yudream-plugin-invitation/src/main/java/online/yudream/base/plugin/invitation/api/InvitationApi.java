package online.yudream.base.plugin.invitation.api;
import java.util.List;
import java.util.Map;
public interface InvitationApi { record Relation(String inviterUserId,String inviteeUserId,String status,long playMs,long qualifiedAt){}; Relation bind(String inviterUserId,String inviteeUserId); void reportPlaytime(String inviteeUserId,long playMs); Map<String,Object> summary(String userId); List<Relation> relations(String userId); }
