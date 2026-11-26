package online.yudream.plugin.websitecontent.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import online.yudream.plugin.websitecontent.domain.ContentException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;

public final class LotteryService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String COLUMNS = """
            SELECT l.*, (SELECT COUNT(*) FROM website_lottery_entries e WHERE e.lottery_id=l.id) AS total
            FROM website_lotteries l
            """;
    private static final Path CONFIG = Path.of(System.getProperty("website.lottery.config","/app/config/website-lottery.properties"));

    public interface OnlineTime { long millis(String server, String playerUuid, long from, long to); }
    private final OnlineTime onlineTime;
    public LotteryService(OnlineTime onlineTime) { this.onlineTime=onlineTime; }

    public record Prize(String tier_label, String prize_name, int winner_count, int win_chance, boolean is_physical,
                        String reward_type, int reward_amount,
                        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
                        String reward_key) {}
    private record StoredPrize(String tier_label,String prize_name,int winner_count,int win_chance,boolean is_physical,
                               String reward_type,int reward_amount,String reward_key) {
        Prize view(){ return new Prize(tier_label,prize_name,winner_count,win_chance,is_physical,reward_type,reward_amount,reward_key); }
    }
    private record Campaign(String id, String title, String description, long start_time, long end_time,
                            int min_server_days, int max_inactive_days, int playtime_days, java.math.BigDecimal min_online_hours,
                            String playtime_server, boolean drawn, int entryCount, List<Prize> prizes) {}
    public record Eligibility(boolean eligible, boolean joined, String reason, int entryCount) {}

    private static Properties config() throws IOException {
        var cfg = new Properties();
        try (var stream = Files.newInputStream(CONFIG)) { cfg.load(stream); }
        return cfg;
    }
    private interface Operation<T> { T run(Connection db) throws Exception; }
    private <T> T transaction(Operation<T> operation) {
        try {
            var cfg = config();
            try (var db = DriverManager.getConnection(cfg.getProperty("url"),cfg.getProperty("user"),cfg.getProperty("password"))) {
                db.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
                db.setAutoCommit(false);
                try {
                    var result = operation.run(db);
                    db.commit();
                    return result;
                } catch (Exception e) { db.rollback(); throw e; }
            }
        } catch (ContentException e) { throw e; }
        catch (Exception e) {
            System.getLogger("website-content").log(System.Logger.Level.WARNING,"抽奖存储操作失败",e);
            throw new ContentException(503,"UNAVAILABLE","抽奖服务暂不可用，请稍后重试");
        }
    }
    private static Campaign read(ResultSet r) throws Exception {
        return new Campaign(r.getString("id"),r.getString("title"),r.getString("description"),
                r.getLong("start_ms"),r.getLong("end_ms"),r.getInt("min_server_days"),r.getInt("max_inactive_days"),
                r.getInt("playtime_days"),java.math.BigDecimal.valueOf(r.getLong("playtime_ms")).divide(java.math.BigDecimal.valueOf(3600000)),
                r.getString("playtime_server"),r.getBoolean("drawn"),r.getInt("total"),
                JSON.readValue(r.getString("prizes"), new TypeReference<List<StoredPrize>>() {}).stream().map(StoredPrize::view).toList());
    }
    private Campaign find(Connection db,String id,boolean lock) throws Exception {
        try (var q = db.prepareStatement(COLUMNS + " WHERE l.id=?" + (lock ? " FOR UPDATE" : ""))) {
            q.setString(1,id);
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new ContentException(404,"NOT_FOUND","活动不存在");
                return read(r);
            }
        }
    }
    public List<?> list() {
        return transaction(db -> {
            var result = new ArrayList<Campaign>();
            try (var q=db.prepareStatement(COLUMNS+" ORDER BY start_ms DESC,id"); var rows=q.executeQuery()) {
                while (rows.next()) result.add(read(rows));
            }
            return result;
        });
    }
    public Object detail(String id) { return transaction(db -> find(db,id,false)); }

    public Object deliveries(String id, int page) {
        return transaction(db -> {
            var campaign = find(db,id,false);
            var rows = new ArrayList<Map<String,String>>();
            try (var q = db.prepareStatement("""
                    SELECT e.player_name,w.prize_index,w.delivery_status
                    FROM website_lottery_winners w JOIN website_lottery_entries e
                    ON w.lottery_id=e.lottery_id AND w.owner_id=e.owner_id
                    WHERE w.lottery_id=? ORDER BY w.owner_id LIMIT 21 OFFSET ?
                    """)) {
                q.setString(1,id);
                q.setLong(2,(page-1L)*20);
                try (var r=q.executeQuery()) {
                    while(r.next()) rows.add(Map.of("player",r.getString(1),
                            "prize",campaign.prizes().get(r.getInt(2)).prize_name(),"status",r.getString(3)));
                }
            }
            return Map.of("items",rows.stream().limit(20).toList(),"hasNext",rows.size()>20);
        });
    }

    private static ContentException invalid(String msg) { return new ContentException(400,"INVALID",msg); }
    private static String text(JsonNode n,String key,int max) {
        String value=n.path(key).asText("").trim();
        if (value.isEmpty() || value.length()>max) throw invalid("请检查字段 "+key);
        return value;
    }
    private static int number(JsonNode n,String key,int fallback,int min,int max) {
        if (!n.has(key)) return fallback;
        var v=n.get(key);
        if (!v.isIntegralNumber() || !v.canConvertToInt() || v.intValue()<min || v.intValue()>max) throw invalid("请检查字段 "+key);
        return v.intValue();
    }
    public Object create(String body) {
        JsonNode spec;
        try { spec=JSON.readTree(body); } catch (Exception e) { throw invalid("活动格式错误"); }
        if (spec==null || !spec.isObject()) throw invalid("活动格式错误");
        String title=text(spec,"title",120);
        String description=spec.path("description").asText("").trim();
        long start=spec.path("start_time").asLong(0), end=spec.path("end_time").asLong(0);
        if(description.length()>2000 || start<=0 || end<=Math.max(start,System.currentTimeMillis())) throw invalid("请检查活动时间和说明");
        int days=number(spec,"min_server_days",0,0,36500), recent=number(spec,"max_inactive_days",0,0,36500);
        int window=number(spec,"playtime_days",0,0,36500);
        var hoursNode=spec.path("min_online_hours");
        if(!hoursNode.isMissingNode() && !hoursNode.isNumber()) throw invalid("累计小时数必须是数字");
        var hours=hoursNode.isMissingNode()?java.math.BigDecimal.ZERO:hoursNode.decimalValue().stripTrailingZeros();
        if(hours.signum()<0 || hours.scale()>3 || hours.compareTo(java.math.BigDecimal.valueOf(window*24L))>0 ||
                (window==0)!=(hours.signum()==0)) throw invalid("请同时设置统计天数和累计小时数，时长不能超过统计窗口");
        long minimum=hours.multiply(java.math.BigDecimal.valueOf(3600000)).longValueExact();
        String server=spec.path("playtime_server").asText("").trim();
        if(window>0 && !server.matches("[A-Za-z0-9_-]{1,64}")) throw invalid("请选择统计区服");
        if(!spec.path("prizes").isArray() || spec.get("prizes").isEmpty() || spec.get("prizes").size()>50) throw invalid("请设置 1 至 50 个奖项");
        var prizes=new ArrayList<StoredPrize>();
        for(var p:spec.get("prizes")) {
            String kind=p.path("reward_type").asText(p.path("is_physical").asBoolean(false)?"physical":"manual");
            if(!Set.of("manual","physical","money","points","command").contains(kind)) throw invalid("奖品类型无效");
            String key=p.path("reward_key").asText("");
            if(p.has("reward_command") || ("command".equals(kind) && !key.matches("[a-zA-Z0-9_-]{1,64}")))
                throw invalid("游戏指令奖品请填写游戏服已配置的奖励标识");
            int amount=number(p,"reward_amount",0,0,Integer.MAX_VALUE);
            if(("money".equals(kind)||"points".equals(kind)) && amount<1) throw invalid("游戏奖品金额必须大于零");
            prizes.add(new StoredPrize(text(p,"tier_label",40),text(p,"prize_name",120),number(p,"winner_count",1,1,10000),
                    number(p,"win_chance",0,0,100),"physical".equals(kind),kind,amount,key));
        }
        String id=UUID.randomUUID().toString();
        return transaction(db -> {
            try(var q=db.prepareStatement("INSERT INTO website_lotteries(id,title,description,start_ms,end_ms,min_server_days,max_inactive_days,prizes,playtime_days,playtime_ms,playtime_server) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                q.setString(1,id);q.setString(2,title);q.setString(3,description);q.setLong(4,start);q.setLong(5,end);
                q.setInt(6,days);q.setInt(7,recent);q.setString(8,JSON.writeValueAsString(prizes));
                q.setInt(9,window);q.setLong(10,minimum);q.setString(11,window==0?"":server);q.executeUpdate();
            }
            return find(db,id,false);
        });
    }
    private static String network(String id,String ip,String gateway) throws Exception {
        String key=config().getProperty("gateway","");
        if(key.length()<32 || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),gateway.getBytes(StandardCharsets.UTF_8))
                || !ip.matches("[0-9a-fA-F:.]{2,45}")) throw new ContentException(403,"GATEWAY","请从官网进入抽奖大厅");
        var mac=javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((id+"/"+ip).getBytes(StandardCharsets.US_ASCII)));
    }
    public Eligibility participate(String id,String owner,String ip,String gateway,boolean submit) {
        return transaction(db -> {
            Campaign c=find(db,id,true);
            var hash=network(id,ip,gateway);
            int count=c.entryCount();
            try(var q=db.prepareStatement("SELECT owner_id FROM website_lottery_entries WHERE lottery_id=? AND (owner_id=? OR network_hash=?) ORDER BY (owner_id=?) DESC")) {
                q.setString(1,id);q.setString(2,owner);q.setString(3,hash);q.setString(4,owner);
                try(var r=q.executeQuery()) {
                    if(r.next()){
                        boolean self=owner.equals(r.getString(1));
                        return new Eligibility(false,self,self?"已报名":"该网络已有其他账号报名",count);
                    }
                }
            }
            long now=System.currentTimeMillis();
            if(c.drawn() || now>=c.end_time()) return new Eligibility(false,false,"报名已结束",count);
            if(now<c.start_time()) return new Eligibility(false,false,"活动尚未开始",count);
            String name;
            String uuid;
            try(var q=db.prepareStatement("""
                    SELECT m.player_name,p.firstSeen,p.lastSeen,m.profile_uuid FROM website_primary_profiles m
                    JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid
                    AND m.player_name=p.lastNickname WHERE m.owner_id=?
                    """)) {
                q.setString(1,owner);
                try(var r=q.executeQuery()) {
                    if(!r.next()) return new Eligibility(false,false,"请先开通官网主号",count);
                    name=r.getString(1);
                    uuid=r.getString(4);
                    var first=r.getTimestamp(2);var last=r.getTimestamp(3);
                    if(c.min_server_days()>0 && (first==null || now-first.getTime()<86400000L*c.min_server_days()))
                        return new Eligibility(false,false,"需要进服满 "+c.min_server_days()+" 天",count);
                    if(c.max_inactive_days()>0 && (last==null || now-last.getTime()>86400000L*c.max_inactive_days()))
                        return new Eligibility(false,false,"需要最近 "+c.max_inactive_days()+" 天内登录过服务器",count);
                }
            }
            if(c.playtime_days()>0) {
                String playerId=uuid.replaceFirst("(?i)^([0-9a-f]{8})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{4})([0-9a-f]{12})$","$1-$2-$3-$4-$5");
                long played=onlineTime.millis(c.playtime_server(),playerId,now-c.playtime_days()*86400000L,now);
                if(played<c.min_online_hours().multiply(java.math.BigDecimal.valueOf(3600000)).longValueExact())
                    return new Eligibility(false,false,"最近 "+c.playtime_days()+" 天主号累计在线需满 "+c.min_online_hours().toPlainString()+" 小时，已累计 "+played/60000+" 分钟",count);
            }
            if(!submit) return new Eligibility(true,false,"",count);
            try(var q=db.prepareStatement("INSERT INTO website_lottery_entries(lottery_id,owner_id,player_name,network_hash,player_uuid) VALUES(?,?,?,?,?)")) {
                q.setString(1,id);q.setString(2,owner);q.setString(3,name);q.setString(4,hash);q.setString(5,uuid);q.executeUpdate();
            }
            return new Eligibility(false,true,"报名成功",count+1);
        });
    }
    public void drawDue() {
        if (!Files.isRegularFile(CONFIG)) return;
        List<String> ids=transaction(db -> {
            // A lost claim response leaves no durable receipt on the game server.
            // Keep it visible for reconciliation without putting it back on the payout queue.
            try (var expire=db.prepareStatement("""
                    UPDATE website_lottery_winners SET delivery_status='UNCONFIRMED'
                    WHERE delivery_status='CLAIMED' AND delivery_updated<?
                    """)) {
                expire.setLong(1,System.currentTimeMillis()-java.time.Duration.ofMinutes(10).toMillis());
                expire.executeUpdate();
            }
            var due=new ArrayList<String>();
            try(var q=db.prepareStatement("SELECT id FROM website_lotteries WHERE drawn=0 AND end_ms<=? ORDER BY end_ms LIMIT 32")) {
                q.setLong(1,System.currentTimeMillis());
                try(var r=q.executeQuery()){while(r.next())due.add(r.getString(1));}
            }
            return due;
        });
        for(String id:ids) draw(id);
    }
    public Object draw(String id) {
        return transaction(db -> {
            Campaign c=find(db,id,true);
            if(c.drawn()) return Map.of("drawn",true);
            if(c.end_time()>System.currentTimeMillis()) throw invalid("报名尚未结束");
            var owners=new ArrayList<String>();
            try(var q=db.prepareStatement("SELECT owner_id FROM website_lottery_entries WHERE lottery_id=?")){
                q.setString(1,id);try(var r=q.executeQuery()){while(r.next())owners.add(r.getString(1));}
            }
            Collections.shuffle(owners,RANDOM);
            try(var insert=db.prepareStatement("INSERT INTO website_lottery_winners(lottery_id,owner_id,prize_index,delivery_status) VALUES(?,?,?,?)")){
                for(int i=0;i<c.prizes().size();i++){
                    var prize=c.prizes().get(i);int remaining=prize.winner_count();
                    var it=owners.iterator();
                    while(remaining>0 && it.hasNext()){
                        String owner=it.next();
                        if(prize.win_chance()>0 && RANDOM.nextInt(100)>=prize.win_chance()) continue;
                        insert.setString(1,id);insert.setString(2,owner);insert.setInt(3,i);
                        insert.setString(4,Arrays.asList("money","points","command").contains(prize.reward_type())?"PENDING":"MANUAL");
                        insert.addBatch();
                        it.remove();remaining--;
                    }
                }
                insert.executeBatch();
            }
            try(var q=db.prepareStatement("UPDATE website_lotteries SET drawn=1 WHERE id=?")) {
                q.setString(1,id);q.executeUpdate();
            }
            return Map.of("drawn",true);
        });
    }
    public Object winners(String id) {
        return transaction(db -> {
            Campaign c=find(db,id,false);
            if(!c.drawn()) throw invalid("活动尚未开奖");
            var winners=new ArrayList<Map<String,Object>>();
            try(var q=db.prepareStatement("""
                    SELECT w.prize_index,e.player_name FROM website_lottery_winners w JOIN website_lottery_entries e
                    ON w.lottery_id=e.lottery_id AND w.owner_id=e.owner_id WHERE w.lottery_id=? ORDER BY w.prize_index,e.player_name
                    """)){
                q.setString(1,id);try(var r=q.executeQuery()){while(r.next()){
                    var prize=c.prizes().get(r.getInt(1));
                    winners.add(Map.of("tier_label",prize.tier_label(),"prize_name",prize.prize_name(),"is_physical",prize.is_physical(),"winner_main_name",r.getString(2)));
                }}
            }
            return Map.of("winners",winners);
        });
    }

    private static void requireDeliveryPlugin(String credential) throws Exception {
        String expected=config().getProperty("deliveryToken","");
        if(expected.length()<32 || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),credential.getBytes(StandardCharsets.UTF_8)))
            throw new ContentException(403,"DELIVERY_AUTH","发奖插件身份无效");
    }

    public Object claimDelivery(String credential) {
        return transaction(db -> {
            requireDeliveryPlugin(credential);
            try(var q=db.prepareStatement("""
                    SELECT w.lottery_id,w.owner_id,w.prize_index,l.prizes,e.player_name,e.player_uuid
                    FROM website_lottery_winners w JOIN website_lotteries l ON l.id=w.lottery_id
                    JOIN website_lottery_entries e ON e.lottery_id=w.lottery_id AND e.owner_id=w.owner_id
                    WHERE w.delivery_status='PENDING' AND w.delivery_updated<=?
                    ORDER BY w.delivery_updated,w.lottery_id,w.owner_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """)) {
                q.setLong(1,System.currentTimeMillis()-30000);
                try(var r=q.executeQuery()){
                    if(!r.next()) return Map.of("available",false);
                    String id=r.getString(1), owner=r.getString(2);
                    var prizes=JSON.readValue(r.getString(4),new TypeReference<List<StoredPrize>>(){});
                    var prize=prizes.get(r.getInt(3));
                    String claim=UUID.randomUUID().toString();
                    try(var update=db.prepareStatement("UPDATE website_lottery_winners SET delivery_status='CLAIMED',delivery_updated=?,delivery_claim=? WHERE lottery_id=? AND owner_id=? AND delivery_status='PENDING'")){
                        update.setLong(1,System.currentTimeMillis());update.setString(2,claim);update.setString(3,id);update.setString(4,owner);
                        if(update.executeUpdate()!=1) throw new IllegalStateException("奖项领取冲突");
                    }
                    return Map.of("available",true,"lottery",id,"owner",owner,"claim",claim,"uuid",r.getString(6),
                            "player",r.getString(5),"type",prize.reward_type(),"amount",prize.reward_amount(),"key",prize.reward_key());
                }
            }
        });
    }

    private static boolean transition(Connection db,String id,String owner,String claim,String to) throws SQLException {
        try(var q=db.prepareStatement("""
                UPDATE website_lottery_winners SET delivery_status=?,delivery_updated=?
                WHERE lottery_id=? AND owner_id=? AND delivery_status IN ('CLAIMED','UNCONFIRMED') AND delivery_claim=?
                """)){
            q.setString(1,to);q.setLong(2,System.currentTimeMillis());q.setString(3,id);q.setString(4,owner);q.setString(5,claim);
            return q.executeUpdate()==1;
        }
    }

    public Object reportDelivery(String credential,String body) {
        return transaction(db -> {
            requireDeliveryPlugin(credential);
            var n=JSON.readTree(body);
            String id=text(n,"lottery",36),owner=text(n,"owner",20),status=text(n,"status",16);
            if(!Set.of("GRANTED","DISPATCHED","REVIEW","PENDING").contains(status)) throw invalid("发奖结果无效");
            String claim=text(n,"claim",36);
            if(!transition(db,id,owner,claim,status)){
                try(var q=db.prepareStatement("SELECT delivery_status,delivery_claim FROM website_lottery_winners WHERE lottery_id=? AND owner_id=?")){
                    q.setString(1,id);q.setString(2,owner);
                    try(var r=q.executeQuery()){
                        if(!r.next() || !claim.equals(r.getString(2)) || !status.equals(r.getString(1)))
                            // 回执与当前发奖状态冲突：409，data.code 保持 INVALID 兼容既有发奖插件。
                            throw new ContentException(409,"INVALID","发奖状态已变化");
                    }
                }
            }
            return Map.of("status",status);
        });
    }
}
