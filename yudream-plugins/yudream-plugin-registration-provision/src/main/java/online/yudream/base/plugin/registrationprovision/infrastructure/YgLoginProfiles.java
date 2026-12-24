package online.yudream.base.plugin.registrationprovision.infrastructure;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Properties;

/** Access to the game login database through verified website ownership mappings. 测试以子类替换，不要在插件内继承。 */
public class YgLoginProfiles {
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 每个官网账号一个主号加一个小号。 */
    private static final int MAX_ALTS = online.yudream.base.plugin.registrationprovision.api.WebsiteRoles.MAX_GAME_IDS - 1;
    public static final String LIMIT_REACHED = "每个官网账号最多两个游戏 ID（主号 + 一个小号），名额已用完";
    /** 停用中的小号（UUID）是否已让出名额：解绑停用的让出，退群停用的仍占用。 */
    private final java.util.function.Predicate<String> freed;

    public YgLoginProfiles() {
        this(uuid -> false);
    }

    public YgLoginProfiles(java.util.function.Predicate<String> freed) {
        this.freed = freed;
    }

    public void create(String owner, String uuid, String name, String password) {
        create(owner, uuid, name, password, false);
    }

    /** premium=true 时该角色为正版绑定官方角色（UUID = 官方 UUID），同时写入 YGLogin premiumId。 */
    public void create(String owner, String uuid, String name, String password, boolean premium) {
        provision(owner, uuid, name, password, false, premium ? uuid : null);
    }

    /**
     * 正版玩家注册：uniqueId 仍为官网角色 UUID（游戏身份），premiumId 写入玩家确认过的 Mojang UUID，
     * YGLogin 据 premiumId 走正版验证；premiumId 为空时与普通离线档案相同。
     */
    public void createWithPremium(String owner, String uuid, String name, String password, String premiumId) {
        String premium = plain(premiumId);
        if (!premium.isEmpty() && !premium.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("正版 UUID 无效");
        provision(owner, uuid, name, password, false, premium.isEmpty() ? null : premium);
    }

    /**
     * 角色名是否已被共享登录库或官网角色映射占用（不区分大小写）。返回占用方的角色名；无法核对时抛异常。
     */
    public Optional<String> nameHolder(String name) {
        try (var db = connect(); var q = db.prepareStatement("""
                SELECT lastNickname FROM user_profiles WHERE LOWER(lastNickname)=LOWER(?)
                UNION ALL SELECT player_name FROM website_primary_profiles WHERE LOWER(player_name)=LOWER(?)
                UNION ALL SELECT player_name FROM website_alt_profiles WHERE LOWER(player_name)=LOWER(?)
                LIMIT 1
                """)) {
            q.setString(1, name);
            q.setString(2, name);
            q.setString(3, name);
            try (var rows = q.executeQuery()) {
                return rows.next() ? Optional.ofNullable(rows.getString(1)) : Optional.empty();
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** 该 Mojang UUID 是否已作为其他游戏档案的 premiumId / uniqueId。 */
    public boolean premiumTaken(String premiumId) {
        String premium = plain(premiumId);
        if (!premium.matches("[0-9a-f]{32}")) return false;
        try (var db = connect(); var q = db.prepareStatement(
                "SELECT 1 FROM user_profiles WHERE REPLACE(LOWER(premiumId),'-','')=? OR REPLACE(LOWER(uniqueId),'-','')=? LIMIT 1")) {
            q.setString(1, premium);
            q.setString(2, premium);
            try (var rows = q.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    public void provisionAlt(String owner, String uuid, String name, String password) {
        provisionAlt(owner, uuid, name, password, false);
    }

    public void provisionAlt(String owner, String uuid, String name, String password, boolean premium) {
        provision(owner, uuid, name, password, true, premium ? uuid : null);
    }

    /**
     * 正版改名/绑定前的只读冲突核对：新名称已是共享登录库中其他档案的角色名（离线老玩家、他人主号/小号），
     * 且该档案既不是本官方 UUID 也不以本官方 UUID 为 premiumId 时返回原因。无法核对时抛异常（fail-closed）。
     */
    public java.util.Optional<String> officialNameConflict(String officialUuid, String name) {
        String uuid = plain(officialUuid);
        try (var db = connect()) {
            return nameConflict(db, linkedGameId(db, uuid, false).orElse(uuid), name, false);
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** 正版账号的游戏档案归属其他官网账号（不自动迁移：映射表没有 owner 列更新权限，也不应自动转移档案）。 */
    static final String FOREIGN_OWNER = "该正版账号的游戏档案仍归属另一个官网账号，需管理员迁移后才能绑定到本账号";
    /** 官网映射中「已解除」的角色名前缀：# 不是合法游戏名字符，不会与真实角色名或名称查询冲突。 */
    static final String RELEASED_PREFIX = "#";
    private static final String[] MAPPING_TABLES = {"website_primary_profiles", "website_alt_profiles"};

    static String releasedName(String profileUuid) {
        return RELEASED_PREFIX + plain(profileUuid).substring(0, 15);
    }

    static boolean isReleased(String mappedName) {
        return mappedName != null && mappedName.startsWith(RELEASED_PREFIX);
    }

    /** 小号解绑停用（QQ / 官网解绑小号）的映射名前缀：! 同样不是合法游戏名字符。正版同步不会自动恢复它。 */
    static final String REVOKED_PREFIX = "!";

    static String revokedName(String profileUuid) {
        return REVOKED_PREFIX + plain(profileUuid).substring(0, 15);
    }

    static boolean isRevoked(String mappedName) {
        return mappedName != null && mappedName.startsWith(REVOKED_PREFIX);
    }

    /** 停用（正版解除或小号解绑）的映射：不再列入角色、不能改密、不能承载正版。 */
    static boolean isInactive(String mappedName) {
        return isReleased(mappedName) || isRevoked(mappedName);
    }

    private record Mapping(String table, String owner, String playerName) {
    }

    /** 已关联该官方 UUID 的游戏档案（premiumId 或 uniqueId 等于官方 UUID）；没有时为空。 */
    private static Optional<String> linkedGameId(Connection db, String officialUuid, boolean lock) throws SQLException {
        String sql = "SELECT uniqueId FROM user_profiles WHERE REPLACE(LOWER(premiumId),'-','')=? OR REPLACE(LOWER(uniqueId),'-','')=?";
        try (var query = db.prepareStatement(sql + (lock ? " FOR UPDATE" : ""))) {
            query.setString(1, officialUuid);
            query.setString(2, officialUuid);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                String gameId = plain(rows.getString(1));
                if (rows.next()) throw new IllegalStateException("正版 UUID 对应多个游戏档案，请联系管理员");
                return Optional.of(gameId);
            }
        }
    }

    private static Optional<Mapping> mapping(Connection db, String profileUuid, boolean lock) throws SQLException {
        Mapping found = null;
        for (String table : MAPPING_TABLES) {
            try (var q = db.prepareStatement("SELECT owner_id, player_name FROM " + table + " WHERE profile_uuid=?" + (lock ? " FOR UPDATE" : ""))) {
                q.setString(1, profileUuid);
                try (var rows = q.executeQuery()) {
                    if (rows.next()) {
                        if (found != null) throw new IllegalStateException("游戏档案同时存在主号与小号映射，请联系管理员");
                        found = new Mapping(table, rows.getString(1), rows.getString(2));
                    }
                }
            }
        }
        return Optional.ofNullable(found);
    }

    /** 离线角色转正版候选：owner 名下名为 name、已开通游戏登录的档案（返回 uniqueId 与当前 premiumId）。 */
    private static Optional<String[]> convertible(Connection db, String owner, String name, boolean lock) throws SQLException {
        try (var q = db.prepareStatement("SELECT p.uniqueId, p.premiumId " + OWNED + " WHERE m.player_name=?" + (lock ? " FOR UPDATE" : ""))) {
            q.setString(1, owner);
            q.setString(2, owner);
            q.setString(3, name);
            try (var rows = q.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                String[] found = {plain(rows.getString(1)), plain(rows.getString(2))};
                if (rows.next()) throw new IllegalStateException("同名游戏档案不唯一，请联系管理员");
                return Optional.of(found);
            }
        }
    }

    /**
     * 正版绑定 / 改名前的只读核对（含归属）：正版档案归属其他官网账号、离线转正版的档案已关联其他正版，
     * 或新名称被他人占用时返回原因。无法核对时抛异常（fail-closed）。
     */
    public Optional<String> officialBindConflict(String owner, String officialUuid, String name) {
        String official = plain(officialUuid);
        try (var db = connect()) {
            Optional<String> linked = linkedGameId(db, official, false);
            String subject = official;
            if (linked.isPresent()) {
                subject = linked.get();
                Optional<Mapping> mapped = mapping(db, subject, false);
                if (mapped.isPresent() && !mapped.get().owner().equals(owner)) return Optional.of(FOREIGN_OWNER);
            } else {
                Optional<String[]> candidate = convertible(db, owner, name, false);
                if (candidate.isPresent()) {
                    if (!candidate.get()[1].isEmpty()) return Optional.of("你的游戏档案「" + name + "」已关联其他正版账号，请联系管理员");
                    subject = candidate.get()[0];
                }
            }
            if (ownRevokedAltNamed(db, owner, name)) {
                return Optional.of("角色名「" + name + "」是你已解绑停用的小号，请先在官网重新开通该小号的游戏登录，再绑定正版");
            }
            return nameConflict(db, subject, name, false);
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    private static boolean ownRevokedAltNamed(Connection db, String owner, String name) throws SQLException {
        try (var q = db.prepareStatement("SELECT m.player_name FROM website_alt_profiles m JOIN user_profiles p"
                + " ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid WHERE m.owner_id=? AND p.lastNickname=?")) {
            q.setString(1, owner);
            q.setString(2, name);
            try (var rows = q.executeQuery()) {
                while (rows.next()) if (isRevoked(rows.getString(1))) return true;
                return false;
            }
        }
    }

    /** 该官方 UUID 已关联到 owner 名下另一个（非官方 UUID 的）角色档案时返回其 UUID，例如离线角色已转正版。 */
    public Optional<String> linkedRoleUuid(String owner, String officialUuid) {
        String official = plain(officialUuid);
        try (var db = connect()) {
            Optional<String> linked = linkedGameId(db, official, false).filter(id -> !id.equals(official));
            if (linked.isEmpty()) return Optional.empty();
            Optional<Mapping> mapped = mapping(db, linked.get(), false);
            return mapped.filter(m -> m.owner().equals(owner) && !isInactive(m.playerName())).map(m -> linked.get());
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** owner 的角色 roleUuid 是否已经或可以承载该正版身份（离线角色转正版：只写 premiumId，进服 UUID 不变）。 */
    public boolean canAttach(String owner, String officialUuid, String roleUuid) {
        String official = plain(officialUuid);
        String role = plain(roleUuid);
        if (!role.matches("[0-9a-f]{32}")) return false;
        try (var db = connect()) {
            Optional<String> linked = linkedGameId(db, official, false);
            if (linked.isPresent() && !linked.get().equals(role)) return false;
            Optional<Mapping> mapped = mapping(db, role, false);
            if (mapped.isEmpty() || !mapped.get().owner().equals(owner) || isInactive(mapped.get().playerName())) return false;
            try (var q = db.prepareStatement("SELECT premiumId FROM user_profiles WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
                q.setString(1, role);
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) return false;
                    String premium = plain(rows.getString(1));
                    return premium.isEmpty() || premium.equals(official);
                }
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** 小号停用结果：NONE 无游戏登录映射；FOREIGN 映射属于其他官网账号（不动）；REVOKED 本次停用；ALREADY 已停用。 */
    public enum Revoke { NONE, FOREIGN, REVOKED, ALREADY }

    /**
     * 解绑小号 = 停用该小号的游戏登录（只用 UPDATE，网站账号没有 DELETE 权限）：
     * 游戏密码换成随机不可知值（不能置 NULL：无密码档案会被游戏内 /register 抢占），清除 premiumId 与 skinId
     * （正版与皮肤库两条免密路径一并关闭），小号映射名改为「!…」（不再列入游戏角色、不能改密，正版同步也不恢复）。
     * 角色名仍由档案占用。幂等；本人以后在官网为该小号重新设置游戏密码即恢复（{@link #provisionAlt}）。
     * owner 为 null 时（管理员删除绑定）按映射上的归属停用。失败时抛异常且不写入。
     */
    public Revoke revokeAlt(String owner, String profileUuid) {
        return lock(owner, profileUuid, false, snapshot -> { }).result();
    }

    /** 停用前的游戏登录状态（供重新开通时恢复正版 / 皮肤库关联）。table 为映射所在表，owner 为映射归属。 */
    public record Snapshot(String table, String owner, String uuid, String name, String premiumId, String skinId) {
        public boolean primary() { return "website_primary_profiles".equals(table); }
    }

    public record Locked(Revoke result, Snapshot snapshot) {}

    /**
     * 停用游戏登录（主号或小号映射均可，用于退群）：与 {@link #revokeAlt} 相同的锁定方式。
     * beforeCommit 在写入前、同一事务内收到停用前快照（premiumId / skinId 等），抛异常则整体回滚。
     */
    public Locked lockGameLogin(String owner, String profileUuid, java.util.function.Consumer<Snapshot> beforeCommit) {
        return lock(owner, profileUuid, true, beforeCommit);
    }

    public Locked lockGameLogin(String owner, String profileUuid, boolean includePrimary, java.util.function.Consumer<Snapshot> beforeCommit) {
        return lock(owner, profileUuid, includePrimary, beforeCommit);
    }

    private Locked lock(String owner, String profileUuid, boolean includePrimary, java.util.function.Consumer<Snapshot> beforeCommit) {
        String uuid = plain(profileUuid);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("游戏档案 UUID 无效");
        for (int left = 2; ; left--) {
            try {
                return lockOnce(owner, uuid, includePrimary, beforeCommit);
            } catch (IllegalStateException error) {
                // 与正版改名等事务互相等待时，数据库会让其中一个失败重来（1213）；退群停用不能因此漏掉。快照按 UUID 保存，可以重复
                if (left == 0 || !(error.getCause() instanceof SQLException sql) || sql.getErrorCode() != 1213) throw error;
            }
        }
    }

    private Locked lockOnce(String owner, String uuid, boolean includePrimary, java.util.function.Consumer<Snapshot> beforeCommit) {
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                Locked result = lock(db, owner, uuid, includePrimary, beforeCommit);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin game login lock SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("游戏登录停用失败，请稍后重试或联系管理员", error);
        }
    }

    private static Locked lock(Connection db, String owner, String uuid, boolean includePrimary,
                               java.util.function.Consumer<Snapshot> beforeCommit) throws SQLException {
        String table = null;
        String mappedOwner = null;
        String mappedName = null;
        for (String candidate : includePrimary ? MAPPING_TABLES : new String[]{"website_alt_profiles"}) {
            try (var q = db.prepareStatement("SELECT owner_id, player_name FROM " + candidate + " WHERE profile_uuid=? FOR UPDATE")) {
                q.setString(1, uuid);
                try (var rows = q.executeQuery()) {
                    if (rows.next()) {
                        if (table != null) throw new IllegalStateException("游戏档案同时存在主号与小号映射，请联系管理员");
                        table = candidate;
                        mappedOwner = rows.getString(1);
                        mappedName = rows.getString(2);
                    }
                }
            }
        }
        if (table == null) return new Locked(Revoke.NONE, null);
        if (owner != null && !owner.equals(mappedOwner)) return new Locked(Revoke.FOREIGN, null);
        String premium = null;
        String skin = null;
        String nickname = null;
        boolean skinColumn = hasSkinColumn(db);
        try (var q = db.prepareStatement("SELECT premiumId, lastNickname" + (skinColumn ? ", skinId" : "")
                + " FROM user_profiles WHERE REPLACE(LOWER(uniqueId),'-','')=? FOR UPDATE")) {
            q.setString(1, uuid);
            try (var rows = q.executeQuery()) {
                if (rows.next()) {
                    premium = rows.getString(1);
                    nickname = rows.getString(2);
                    if (skinColumn) skin = rows.getString(3);
                }
            }
        }
        Snapshot snapshot = new Snapshot(table, mappedOwner, uuid, nickname, blankToNull(plain(premium)), blankToNull(plain(skin)));
        if (isRevoked(mappedName)) return new Locked(Revoke.ALREADY, snapshot);
        beforeCommit.accept(snapshot);
        byte[] lock = new byte[32];
        RANDOM.nextBytes(lock);
        String clearSkin = skinColumn ? ", skinId=NULL" : "";
        try (var update = db.prepareStatement("UPDATE user_profiles SET hashedPassword=?, premiumId=NULL" + clearSkin
                + " WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
            update.setString(1, hash(HexFormat.of().formatHex(lock)));
            update.setString(2, uuid);
            if (update.executeUpdate() > 1) throw new IllegalStateException("游戏档案 UUID 重复，请联系管理员");
        }
        try (var update = db.prepareStatement("UPDATE " + table + " SET player_name=? WHERE owner_id=? AND profile_uuid=?")) {
            update.setString(1, revokedName(uuid));
            update.setString(2, mappedOwner);
            update.setString(3, uuid);
            if (update.executeUpdate() != 1) throw new IllegalStateException("映射已变化，请稍后重试");
        }
        return new Locked(Revoke.REVOKED, snapshot);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 重新开通已停用（「!…」）的主号 / 小号：新游戏密码，恢复 premiumId 与 skinId（skinId 已被其他档案使用时不恢复）。
     * 映射未处于停用状态时按普通开通处理（幂等）。
     */
    public void reopen(String owner, String uuid, String name, String password, boolean alt, String premium, String skinId) {
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                String table = alt ? "website_alt_profiles" : "website_primary_profiles";
                String mapped = null;
                try (var q = db.prepareStatement("SELECT player_name FROM " + table + " WHERE owner_id=? AND profile_uuid=? FOR UPDATE")) {
                    q.setString(1, owner);
                    q.setString(2, plain(uuid));
                    try (var rows = q.executeQuery()) {
                        if (rows.next()) mapped = rows.getString(1);
                    }
                }
                if (isRevoked(mapped)) {
                    requireSlot(db, owner, plain(uuid), alt);
                    reopenProfile(db, owner, plain(uuid), name, password, blankToNull(plain(premium)), table, blankToNull(plain(skinId)));
                } else {
                    writeProfile(db, owner, plain(uuid), name, password, alt, blankToNull(plain(premium)));
                }
                db.commit();
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin reopen SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("游戏档案写入失败，请稍后重试或联系管理员", error);
        }
    }

    /** 解除结果：NONE 无关联档案；FOREIGN 档案不属于该用户（不动）；PREMIUM_CLEARED 离线档案清除 premiumId；DISABLED 官方角色档案停用。 */
    public enum Release { NONE, FOREIGN, PREMIUM_CLEARED, DISABLED }

    /**
     * 正版绑定解除（官方 UUID 不再属于该用户）：
     * <ul>
     *   <li>离线档案（uniqueId ≠ 官方 UUID，只带 premiumId）：清除 premiumId，离线档案与密码照常保留；</li>
     *   <li>官方角色档案（uniqueId = 官方 UUID）：清除 premiumId 与 skinId，游戏密码重置为随机不可知值（锁定），官网映射名改为「#…」停用
     *       （不再列入游戏角色、不能改密；名称仍由档案占用）。同一账号重新绑定同一正版时自动恢复。</li>
     * </ul>
     * 只需要已授予的列级 UPDATE 权限。失败时抛异常且不写入。
     */
    public Release releaseOfficial(String owner, String officialUuid) {
        String official = plain(officialUuid);
        if (!official.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("正版 UUID 无效");
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                Release result = release(db, owner, official);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin official release SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("游戏档案正版信息清除失败，请稍后重试或联系管理员", error);
        }
    }

    /**
     * 注册时误点正版的角色转回离线：只清除 premiumId，角色名、进服 UUID（uniqueId）和进服密码都不变。
     * 只限从未进过服的档案——误点的人过不了正版验证，进过服的说明确实是正版本人。
     * beforeCommit 在同一事务内收到原正版 UUID，抛异常则整体回滚。返回进服 UUID。
     */
    public String revertPremium(String owner, String name, java.util.function.Consumer<String> beforeCommit) {
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                String gameId, premium;
                try (var q = db.prepareStatement("SELECT p.uniqueId,p.premiumId,p.hashedPassword,p.lastSeen " + OWNED + " WHERE m.player_name=? FOR UPDATE")) {
                    q.setString(1, owner);
                    q.setString(2, owner);
                    q.setString(3, name);
                    try (var rows = q.executeQuery()) {
                        if (!rows.next()) throw new IllegalStateException("没有找到这个游戏角色，或游戏登录已停用");
                        gameId = plain(rows.getString(1));
                        premium = plain(rows.getString(2));
                        String password = rows.getString(3);
                        boolean entered = rows.getTimestamp(4) != null;
                        if (rows.next()) throw new IllegalStateException("角色归属有冲突，请联系管理员");
                        if (premium.isEmpty()) throw new IllegalStateException("这个角色已经是离线角色");
                        if (premium.equals(gameId)) throw new IllegalStateException("这个角色来自微软正版绑定，不能转回离线");
                        if (entered) throw new IllegalStateException("这个角色已经进过服，不能转回离线；确有需要请联系管理员");
                        // 没有密码又没有正版标记的档案会被游戏内注册抢占
                        if (password == null || password.isBlank()) throw new IllegalStateException("请先在「密码安全」设置进服密码，再转回离线");
                    }
                }
                try (var update = db.prepareStatement("UPDATE user_profiles SET premiumId=NULL WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
                    update.setString(1, gameId);
                    if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
                }
                beforeCommit.accept(premium);
                db.commit();
                return gameId;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin premium revert SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("转回离线失败，请稍后重试", error);
        }
    }

    private static Release release(Connection db, String owner, String official) throws SQLException {
        Optional<String> linked = linkedGameId(db, official, true);
        if (linked.isEmpty()) return Release.NONE;
        String gameId = linked.get();
        Optional<Mapping> mapped = mapping(db, gameId, true);
        if (mapped.isEmpty() || !mapped.get().owner().equals(owner)) return Release.FOREIGN;
        if (isRevoked(mapped.get().playerName())) return Release.DISABLED; // 小号已解绑停用：已锁定，保持「!」不被正版恢复
        if (!gameId.equals(official)) {
            try (var q = db.prepareStatement("SELECT lastNickname FROM user_profiles WHERE REPLACE(LOWER(uniqueId),'-','')=? FOR UPDATE")) {
                q.setString(1, gameId);
                try (var rows = q.executeQuery()) {
                    // 清掉 premiumId 后就不再跟随改名：名字还没同步完时先不解除，否则两边名字不同，角色会从官网消失
                    if (rows.next() && !isInactive(mapped.get().playerName()) && !mapped.get().playerName().equals(rows.getString(1))) {
                        throw new IllegalStateException("正版改名「" + rows.getString(1) + "」正在同步，请几分钟后再解绑");
                    }
                }
            }
            try (var update = db.prepareStatement("UPDATE user_profiles SET premiumId=NULL WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
                update.setString(1, gameId);
                if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
            }
            return Release.PREMIUM_CLEARED;
        }
        String clearSkin = hasSkinColumn(db) ? ", skinId=NULL" : "";
        // 不能置 NULL：无密码无 premiumId 的档案在游戏内可被任何人 /register 抢占（官方 UUID 的背包随之泄露）。
        // 改为随机不可知密码：档案锁定，同一账号重新绑定同一正版时恢复 premiumId 走正版验证。
        byte[] lock = new byte[32];
        RANDOM.nextBytes(lock);
        try (var update = db.prepareStatement("UPDATE user_profiles SET premiumId=NULL, hashedPassword=?" + clearSkin
                + " WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
            update.setString(1, hash(HexFormat.of().formatHex(lock)));
            update.setString(2, gameId);
            if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
        }
        if (!isReleased(mapped.get().playerName())) {
            try (var update = db.prepareStatement("UPDATE " + mapped.get().table() + " SET player_name=? WHERE owner_id=? AND profile_uuid=?")) {
                update.setString(1, releasedName(gameId));
                update.setString(2, owner);
                update.setString(3, gameId);
                if (update.executeUpdate() != 1) throw new IllegalStateException("官网角色映射已变化，请稍后重试");
            }
        }
        return Release.DISABLED;
    }

    /**
     * 把官方 UUID 与当前官方角色名写入该官网用户已开通的游戏档案：user_profiles.premiumId = 官方 UUID，
     * lastNickname 与官网主号/小号映射的 player_name 跟随官方改名；uniqueId（进服 UUID）永不改变。
     * 未为该角色开通游戏登录时不写入。名称冲突、归属不一致或 premiumId 已指向其他正版账号时抛异常且不写入。
     */
    public Optional<String> syncOfficial(String owner, String officialUuid, String name) {
        String uuid = plain(officialUuid);
        if (!uuid.matches("[0-9a-f]{32}") || name == null || !name.matches("[A-Za-z0-9_]{1,16}")) {
            throw new IllegalArgumentException("正版档案参数无效");
        }
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                var result = writeOfficial(db, owner, uuid, name);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin official sync SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("游戏档案正版信息写入失败，请稍后重试或联系管理员", error);
        }
    }

    private Optional<String> writeOfficial(Connection db, String owner, String officialUuid, String name) throws SQLException {
        Optional<String> linked = linkedGameId(db, officialUuid, true);
        String uuid;
        boolean converting = false;
        if (linked.isPresent()) {
            uuid = linked.get();
        } else {
            // 离线角色转正版：owner 名下同名、已开通游戏登录且未关联正版的档案只写入 premiumId，进服 UUID 不变。
            Optional<String[]> candidate = convertible(db, owner, name, true);
            if (candidate.isEmpty()) return Optional.empty();
            if (!candidate.get()[1].isEmpty()) throw new IllegalStateException("你的游戏档案「" + name + "」已关联其他正版账号，请联系管理员");
            uuid = candidate.get()[0];
            converting = true;
        }
        Optional<Mapping> mapped = mapping(db, uuid, true);
        if (mapped.isEmpty()) return Optional.empty();
        if (!owner.equals(mapped.get().owner())) throw new IllegalStateException(FOREIGN_OWNER);
        // 小号已解绑停用：正版绑定 / 定时同步不得恢复它（需本人在官网重新开通小号）。
        if (isRevoked(mapped.get().playerName())) return Optional.empty();
        String table = mapped.get().table();
        String mappedName = mapped.get().playerName();
        // 重新绑定同一正版会恢复已解除的小号：恢复前也要有空余名额。
        if (isReleased(mappedName) && "website_alt_profiles".equals(table)) requireSlot(db, owner, uuid, true);
        String premium;
        String nickname;
        try (var q = db.prepareStatement("SELECT premiumId, lastNickname FROM user_profiles WHERE REPLACE(LOWER(uniqueId),'-','')=? FOR UPDATE")) {
            q.setString(1, uuid);
            try (var rows = q.executeQuery()) {
                if (!rows.next()) throw new IllegalStateException("官网映射缺少对应游戏档案，请联系管理员");
                premium = rows.getString(1);
                nickname = rows.getString(2);
                if (rows.next()) throw new IllegalStateException("游戏档案 UUID 重复，请联系管理员");
            }
        }
        if (premium != null && !premium.isBlank() && !officialUuid.equals(plain(premium))) {
            throw new IllegalStateException("游戏档案已关联其他正版账号，请联系管理员");
        }
        if (officialUuid.equals(plain(premium)) && name.equals(nickname) && name.equals(mappedName)) {
            return Optional.of(uuid);
        }
        java.util.Optional<String> conflict = nameConflict(db, uuid, name, true);
        if (conflict.isPresent()) throw new IllegalStateException(conflict.get());
        // 转正版时顺带关闭皮肤库登录：正版档案走正版验证，不再按 skinId 认角色。
        String clearSkin = converting && hasSkinColumn(db) ? ", skinId=NULL" : "";
        try (var update = db.prepareStatement("UPDATE user_profiles SET premiumId=?, lastNickname=?" + clearSkin + " WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
            update.setString(1, officialUuid);
            update.setString(2, name);
            update.setString(3, uuid);
            if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
        }
        if (!name.equals(mappedName)) {
            try (var update = db.prepareStatement("UPDATE " + table + " SET player_name=? WHERE owner_id=? AND profile_uuid=?")) {
                update.setString(1, name);
                update.setString(2, owner);
                update.setString(3, uuid);
                if (update.executeUpdate() != 1) throw new IllegalStateException("官网角色映射已变化，请稍后重试");
            }
        }
        return Optional.of(uuid);
    }

    /** 名称已被其他档案（非本官方 UUID、premiumId 也不是本官方 UUID）或其他官网映射占用时返回原因。 */
    private static java.util.Optional<String> nameConflict(Connection db, String uuid, String name, boolean lock) throws SQLException {
        String suffix = lock ? " FOR UPDATE" : "";
        try (var q = db.prepareStatement("SELECT uniqueId FROM user_profiles WHERE lastNickname=?" + suffix)) {
            q.setString(1, name);
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    if (!uuid.equals(plain(rows.getString(1)))) {
                        return java.util.Optional.of("正版新角色名「" + name + "」已被其他玩家的游戏档案占用，暂不同步改名，请联系管理员处理");
                    }
                }
            }
        }
        for (String table : new String[]{"website_primary_profiles", "website_alt_profiles"}) {
            try (var q = db.prepareStatement("SELECT profile_uuid FROM " + table + " WHERE player_name=?" + suffix)) {
                q.setString(1, name);
                try (var rows = q.executeQuery()) {
                    while (rows.next()) {
                        if (!uuid.equals(plain(rows.getString(1)))) {
                            return java.util.Optional.of("正版新角色名「" + name + "」已被其他官网角色占用，暂不同步改名，请联系管理员处理");
                        }
                    }
                }
            }
        }
        return java.util.Optional.empty();
    }

    /** 生效中的正版角色：name 为登录库角色名（进服时由代理按正版验证结果更新），mappedName 为官网映射名。 */
    public record PremiumRole(String owner, String uuid, String premiumId, String name, String mappedName, boolean primary) {
        /** 代理已按新名放行，官网映射还是旧名。 */
        public boolean drifted() {
            return !name.equals(mappedName);
        }
    }

    public java.util.List<PremiumRole> premiumRoles() {
        return premiumRoles("", null);
    }

    public java.util.List<PremiumRole> premiumRolesOf(String owner) {
        return premiumRoles(" AND m.owner_id=?", owner);
    }

    public java.util.List<PremiumRole> driftedPremiumRoles() {
        return premiumRoles(" AND BINARY p.lastNickname<>BINARY m.player_name", null);
    }

    public Optional<PremiumRole> premiumRole(String officialUuid) {
        return premiumRoles(" AND REPLACE(LOWER(p.premiumId),'-','')=?", plain(officialUuid)).stream().findFirst();
    }

    /** 停用（退群、解绑小号、正版解除）的角色不在内：它们的 premiumId 已清空，映射名以 ! 或 # 开头。 */
    private static java.util.List<PremiumRole> premiumRoles(String condition, String value) {
        String sql = "SELECT m.owner_id,m.profile_uuid,p.premiumId,p.lastNickname,m.player_name,m.main FROM ("
                + "SELECT owner_id,profile_uuid,player_name,1 AS main FROM website_primary_profiles"
                + " UNION ALL SELECT owner_id,profile_uuid,player_name,0 AS main FROM website_alt_profiles"
                + ") m JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid"
                + " WHERE p.premiumId<>'' AND p.lastNickname<>'' AND LEFT(m.player_name,1) NOT IN ('!','#')" + condition;
        try (var db = connect(); var q = db.prepareStatement(sql)) {
            if (value != null) q.setString(1, value);
            var result = new java.util.ArrayList<PremiumRole>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    result.add(new PremiumRole(rows.getString(1), plain(rows.getString(2)), plain(rows.getString(3)),
                            rows.getString(4), rows.getString(5), rows.getBoolean(6)));
                }
            }
            return result;
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    /** 占用某个角色名的游戏档案；premiumId 为空表示离线档案或已停用。 */
    public record NameHolder(String uuid, String premiumId, String name) {}

    public java.util.List<NameHolder> nameHolders(String name) {
        try (var db = connect(); var q = db.prepareStatement("""
                SELECT REPLACE(LOWER(uniqueId),'-',''),premiumId,lastNickname FROM user_profiles WHERE lastNickname=?
                UNION SELECT m.profile_uuid,p.premiumId,p.lastNickname FROM (
                    SELECT profile_uuid FROM website_primary_profiles WHERE player_name=?
                    UNION ALL SELECT profile_uuid FROM website_alt_profiles WHERE player_name=?
                ) m LEFT JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid
                """)) {
            for (int i = 1; i <= 3; i++) q.setString(i, name);
            var result = new java.util.ArrayList<NameHolder>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) result.add(new NameHolder(plain(rows.getString(1)), plain(rows.getString(2)), rows.getString(3)));
            }
            return result;
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    /** settled：名字已与官方一致的官网角色；blocked：新名被别人占用、保持原样的官网角色。 */
    public record NameFollow(java.util.List<PremiumRole> settled, java.util.List<PremiumRole> blocked) {}

    private record Move(String gameId, String premiumId, String name, String loginName, Mapping mapping) {
        boolean unchanged() {
            return name.equals(loginName) && (mapping == null || name.equals(mapping.playerName()));
        }

        PremiumRole role(String login, String mapped) {
            return new PremiumRole(mapping.owner(), gameId, premiumId, login, mapped, "website_primary_profiles".equals(mapping.table()));
        }
    }

    /**
     * 正版改名：登录库角色名与官网映射名一起改成官方当前名，进服 UUID 不变。officialNames 为官方 UUID → 已向官方核对过的当前名。
     * 只按 premiumId 找档案，停用的角色 premiumId 已清空，不会因改名恢复。新名属于别的档案时不抢名，
     * 除非那个档案也在本批里改成了别的名字（两人互换、接用别人放弃的名字）。全部在一个事务内。
     */
    public NameFollow followOfficialNames(java.util.Map<String, String> officialNames) {
        officialNames.forEach((official, name) -> {
            if (!official.matches("[0-9a-f]{32}") || name == null || !name.matches("[A-Za-z0-9_]{1,16}")) {
                throw new IllegalArgumentException("正版档案参数无效");
            }
        });
        try (Connection db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                NameFollow result = followOfficialNames(db, officialNames);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING,
                    "YGLogin premium rename SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("正版改名写入失败，稍后自动重试", error);
        }
    }

    private static NameFollow followOfficialNames(Connection db, java.util.Map<String, String> officialNames) throws SQLException {
        var moves = new java.util.LinkedHashMap<String, Move>();
        for (var entry : officialNames.entrySet()) {
            String gameId, loginName;
            try (var q = db.prepareStatement("SELECT uniqueId,lastNickname FROM user_profiles WHERE REPLACE(LOWER(premiumId),'-','')=? FOR UPDATE")) {
                q.setString(1, entry.getKey());
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) continue;
                    gameId = plain(rows.getString(1));
                    loginName = rows.getString(2);
                    if (rows.next()) throw new IllegalStateException("正版 UUID 对应多个游戏档案，请联系管理员");
                }
            }
            Mapping mapped = mapping(db, gameId, true).orElse(null);
            if (mapped != null && isInactive(mapped.playerName())) continue;
            moves.put(gameId, new Move(gameId, entry.getKey(), entry.getValue(), loginName, mapped));
        }
        var blocked = new java.util.ArrayList<PremiumRole>();
        boolean settled;
        do {
            // 占用者自己也改不成时，它的名字就没有让出来，要重新核对其他人
            settled = true;
            for (Move move : java.util.List.copyOf(moves.values())) {
                if (move.unchanged()) continue;
                boolean free = true;
                for (String holder : holderIds(db, move.name())) {
                    Move other = moves.get(holder);
                    if (!holder.equals(move.gameId()) && (other == null || other.name().equalsIgnoreCase(move.name()))) free = false;
                }
                if (free) continue;
                moves.remove(move.gameId());
                if (move.mapping() != null) blocked.add(move.role(move.loginName(), move.mapping().playerName()));
                settled = false;
            }
        } while (!settled);
        var remapped = moves.values().stream()
                .filter(move -> move.mapping() != null && !move.name().equals(move.mapping().playerName())).toList();
        // 映射名有唯一索引，互换时要先腾出来；~ 不是合法游戏名，事务提交前外面也看不到
        if (remapped.size() > 1) for (Move move : remapped) mapName(db, move, "~" + move.gameId().substring(0, 15));
        for (Move move : moves.values()) {
            if (move.name().equals(move.loginName())) continue;
            try (var update = db.prepareStatement("UPDATE user_profiles SET lastNickname=? WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
                update.setString(1, move.name());
                update.setString(2, move.gameId());
                if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
            }
        }
        for (Move move : remapped) mapName(db, move, move.name());
        return new NameFollow(moves.values().stream().filter(move -> move.mapping() != null)
                .map(move -> move.role(move.name(), move.name())).toList(), java.util.List.copyOf(blocked));
    }

    private static java.util.Set<String> holderIds(Connection db, String name) throws SQLException {
        var ids = new java.util.LinkedHashSet<String>();
        for (String sql : new String[]{"SELECT uniqueId FROM user_profiles WHERE lastNickname=? FOR UPDATE",
                "SELECT profile_uuid FROM website_primary_profiles WHERE player_name=? FOR UPDATE",
                "SELECT profile_uuid FROM website_alt_profiles WHERE player_name=? FOR UPDATE"}) {
            try (var q = db.prepareStatement(sql)) {
                q.setString(1, name);
                try (var rows = q.executeQuery()) {
                    while (rows.next()) ids.add(plain(rows.getString(1)));
                }
            }
        }
        return ids;
    }

    private static void mapName(Connection db, Move move, String name) throws SQLException {
        try (var update = db.prepareStatement("UPDATE " + move.mapping().table() + " SET player_name=? WHERE owner_id=? AND profile_uuid=?")) {
            update.setString(1, name);
            update.setString(2, move.mapping().owner());
            update.setString(3, move.gameId());
            if (update.executeUpdate() != 1) throw new IllegalStateException("官网角色映射已变化，请稍后重试");
        }
    }

    private static String plain(String uuid) {
        return uuid == null ? "" : uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static Path configPath() {
        return Path.of(System.getProperty("yglogin.provision.config", "/app/config/yglogin-provision.properties"));
    }

    /** 本节点是否接入了 YGLogin 建档库；未接入时不可能由本插件开通过游戏登录。 */
    public boolean configured() {
        return Files.isRegularFile(configPath());
    }

    /**
     * 该角色 UUID 是否仍有游戏登录：官网主号/小号映射，或共享登录库中同 UUID 的游戏档案。
     * 无法核对时抛出异常（调用方 fail-closed）。
     */
    public boolean hasGameLogin(String uuid) {
        String normalized = uuid == null ? "" : uuid.replace("-", "").toLowerCase(java.util.Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{32}")) return false;
        try (var db = connect(); var q = db.prepareStatement("""
                SELECT 1 FROM website_primary_profiles WHERE profile_uuid=?
                UNION ALL SELECT 1 FROM website_alt_profiles WHERE profile_uuid=?
                UNION ALL SELECT 1 FROM user_profiles WHERE REPLACE(LOWER(uniqueId),'-','')=?
                LIMIT 1
                """)) {
            q.setString(1, normalized);
            q.setString(2, normalized);
            q.setString(3, normalized);
            try (var rows = q.executeQuery()) {
                if (rows.next()) return true;
            }
            // 已用于皮肤库登录的角色同样不能删除或改名（游戏档案按 skinId 认它）。
            if (!hasSkinColumn(db)) return false;
            try (var skin = db.prepareStatement("SELECT 1 FROM user_profiles WHERE REPLACE(LOWER(skinId),'-','')=? LIMIT 1")) {
                skin.setString(1, normalized);
                try (var rows = skin.executeQuery()) {
                    return rows.next();
                }
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** 官网写共享登录库需要的权限：失败说明（中文）+ 对应 SQL 探针（WHERE 1=0，不读写任何行）。 */
    private static final String[][] PRIVILEGE_PROBES = {
            {"user_profiles: UPDATE(hashedPassword)（游戏密码修改）",
                    "UPDATE user_profiles SET hashedPassword=hashedPassword WHERE 1=0"},
            {"user_profiles: UPDATE(premiumId, lastNickname)（正版绑定 / 正版改名同步）",
                    "UPDATE user_profiles SET premiumId=premiumId, lastNickname=lastNickname WHERE 1=0"},
            {"website_primary_profiles: SELECT ... FOR UPDATE + UPDATE(player_name)（正版改名同步主号映射）",
                    "SELECT profile_uuid FROM website_primary_profiles WHERE 1=0 FOR UPDATE"},
            {"website_primary_profiles: UPDATE(player_name)（正版改名同步主号映射）",
                    "UPDATE website_primary_profiles SET player_name=player_name WHERE 1=0"},
            {"website_alt_profiles: SELECT ... FOR UPDATE + UPDATE(player_name)（正版改名同步小号映射）",
                    "SELECT profile_uuid FROM website_alt_profiles WHERE 1=0 FOR UPDATE"},
            {"website_alt_profiles: UPDATE(player_name)（正版改名同步小号映射）",
                    "UPDATE website_alt_profiles SET player_name=player_name WHERE 1=0"},
    };

    /** 权限探针结果：missing 为缺少的权限说明；grants 为按当前库名与账号生成的补授语句。 */
    public record PrivilegeReport(boolean configured, java.util.List<String> missing, java.util.List<String> grants) {
    }

    /**
     * 只读探测官网账号在共享登录库上的写权限（全部语句 WHERE 1=0 并回滚，不改任何数据）。
     * MySQL 在语句准备阶段校验表/列权限，因此空结果集也能暴露 1142/1143 拒绝。
     * 未接入 YGLogin 建档库时返回 configured=false；连接失败抛异常。
     */
    public PrivilegeReport privilegeReport() {
        if (!configured()) return new PrivilegeReport(false, java.util.List.of(), java.util.List.of());
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            var missing = new java.util.ArrayList<String>();
            try {
                for (String[] probe : PRIVILEGE_PROBES) {
                    try (var statement = db.prepareStatement(probe[1])) {
                        statement.execute();
                    } catch (SQLException error) {
                        if (error.getErrorCode() != 1142 && error.getErrorCode() != 1143) throw error;
                        missing.add(probe[0]);
                    }
                }
                if (hasSkinColumn(db)) {
                    try (var statement = db.prepareStatement("UPDATE user_profiles SET skinId=skinId WHERE 1=0")) {
                        statement.execute();
                    } catch (SQLException error) {
                        if (error.getErrorCode() != 1142 && error.getErrorCode() != 1143) throw error;
                        missing.add("user_profiles: UPDATE(skinId)（皮肤库登录开关）");
                    }
                }
            } finally {
                db.rollback();
            }
            String schema = db.getCatalog() == null ? "<yglogin_db>" : db.getCatalog();
            String account = db.getMetaData().getUserName();
            String grantee = account == null || !account.contains("@") ? "`<website_user>`@`%`"
                    : "`" + account.substring(0, account.indexOf('@')) + "`@`%`";
            var grants = missing.isEmpty() ? java.util.List.<String>of() : java.util.List.of(
                    "GRANT SELECT, INSERT, UPDATE (`hashedPassword`, `premiumId`, `lastNickname`, `skinId`) ON `" + schema + "`.`user_profiles` TO " + grantee + ";",
                    "GRANT SELECT, INSERT, UPDATE (`player_name`) ON `" + schema + "`.`website_primary_profiles` TO " + grantee + ";",
                    "GRANT SELECT, INSERT, UPDATE (`player_name`) ON `" + schema + "`.`website_alt_profiles` TO " + grantee + ";");
            return new PrivilegeReport(true, java.util.List.copyOf(missing), grants);
        } catch (SQLException error) {
            throw new IllegalStateException("游戏登录库权限核对失败：" + error.getMessage(), error);
        }
    }

    private static Connection connect() throws SQLException {
        Path config = configPath();
        Properties db = new Properties();
        try (var in = Files.newInputStream(config)) {
            db.load(in);
        } catch (java.io.IOException error) {
            throw new IllegalStateException("尚未连接 YGLogin 建档服务");
        }
        return DriverManager.getConnection(db.getProperty("url"), db.getProperty("user"), db.getProperty("password"));
    }

    /**
     * 归属按 UUID 认。要求名字一致原本是为了排除停用的映射（映射名为「!…」「#…」）；正版玩家改名进服后，代理先改登录库，
     * 官网映射要核对后才跟上，这段时间只要没有停用就仍是本人角色，不能因为两边名字不同就查不到。
     */
    private static final String OWNED = """
            FROM (
                SELECT profile_uuid, player_name, 1 AS main FROM website_primary_profiles WHERE owner_id=?
                UNION ALL
                SELECT profile_uuid, player_name, 0 AS main FROM website_alt_profiles WHERE owner_id=?
            ) m JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid
            AND (p.lastNickname=m.player_name OR (p.premiumId<>'' AND LEFT(m.player_name,1) NOT IN ('!','#')))
            """;

    /** 共享登录库是否已有该角色名的游戏档案；无法核对时 fail-closed。 */
    public boolean nameTaken(String name) {
        try (var db = connect(); var q = db.prepareStatement("SELECT 1 FROM user_profiles WHERE lastNickname=? LIMIT 1")) {
            q.setString(1, name);
            try (var rows = q.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
        }
    }

    /** 皮肤库登录状态：available=该角色名已开通游戏登录。 */
    public record SkinLogin(boolean available, boolean enabled, boolean premium, String reason) {}

    /**
     * 查询 owner 名下与官网角色同名的游戏档案是否启用皮肤库登录。
     * skinUuid 为官网皮肤库角色 UUID；YGLogin 未升级（没有 skinId 列）时返回不可用。
     */
    public SkinLogin skinLogin(String owner, String skinUuid, String name) {
        try (var db = connect()) {
            if (!hasSkinColumn(db)) return new SkinLogin(false, false, false, "游戏登录插件版本过旧，暂不支持皮肤库登录");
            try (var q = db.prepareStatement("SELECT p.premiumId,p.skinId " + OWNED + " WHERE m.player_name=?")) {
                q.setString(1, owner);
                q.setString(2, owner);
                q.setString(3, name);
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) return new SkinLogin(false, false, false, "该角色尚未开通游戏登录");
                    String premium = rows.getString(1);
                    String skin = plain(rows.getString(2));
                    if (premium != null && !premium.isBlank()) return new SkinLogin(false, false, true, "正版角色使用正版验证，无需皮肤库登录");
                    return new SkinLogin(true, !skin.isEmpty() && skin.equals(plain(skinUuid)), false, "");
                }
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    /** 开启：skinId = 官网角色 UUID；关闭：skinId = NULL。只改这一列，不动密码与进服 UUID。 */
    public SkinLogin setSkinLogin(String owner, String skinUuid, String name, boolean enabled) {
        String uuid = plain(skinUuid);
        if (!uuid.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("角色 UUID 无效");
        try (var db = connect()) {
            if (!hasSkinColumn(db)) throw new IllegalStateException("游戏登录插件版本过旧，暂不支持皮肤库登录");
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try {
                String gameId;
                try (var q = db.prepareStatement("SELECT p.uniqueId,p.premiumId " + OWNED + " WHERE m.player_name=? FOR UPDATE")) {
                    q.setString(1, owner);
                    q.setString(2, owner);
                    q.setString(3, name);
                    try (var rows = q.executeQuery()) {
                        if (!rows.next()) throw new IllegalStateException("该角色尚未开通游戏登录");
                        gameId = rows.getString(1);
                        String premium = rows.getString(2);
                        if (premium != null && !premium.isBlank()) throw new IllegalStateException("正版角色使用正版验证，无需皮肤库登录");
                        if (rows.next()) throw new IllegalStateException("角色归属有冲突，请联系管理员");
                    }
                }
                if (enabled) {
                    try (var q = db.prepareStatement("SELECT 1 FROM user_profiles WHERE REPLACE(LOWER(skinId),'-','')=? AND uniqueId<>? LIMIT 1 FOR UPDATE")) {
                        q.setString(1, uuid);
                        q.setString(2, gameId);
                        try (var rows = q.executeQuery()) {
                            if (rows.next()) throw new IllegalStateException("该官网角色已用于其他游戏档案的皮肤库登录");
                        }
                    }
                }
                try (var update = db.prepareStatement("UPDATE user_profiles SET skinId=? WHERE uniqueId=?")) {
                    update.setString(1, enabled ? uuid : null);
                    update.setString(2, gameId);
                    if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
                }
                db.commit();
                return new SkinLogin(true, enabled, false, "");
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            throw new IllegalStateException("皮肤库登录设置失败，请稍后重试", error);
        }
    }

    private static boolean hasSkinColumn(Connection db) throws SQLException {
        try (var columns = db.getMetaData().getColumns(db.getCatalog(), null, "user_profiles", "skinId")) {
            return columns.next();
        }
    }

    /** notice：给玩家看的改名提示（新正版名被别人占用等），没有时为 null。 */
    public record GameRole(String name, String uuid, boolean primary, boolean premium, String firstSeen, String lastSeen, String notice) {
        public GameRole(String name, String uuid, boolean primary, boolean premium, String firstSeen, String lastSeen) {
            this(name, uuid, primary, premium, firstSeen, lastSeen, null);
        }

        public GameRole withNotice(String text) {
            return new GameRole(name, uuid, primary, premium, firstSeen, lastSeen, text);
        }
    }

    /** 官网主号 / 小号映射；name 取角色名（停用后映射名被替换，角色名仍在 user_profiles.lastNickname）。 */
    public record RoleMapping(String owner, String uuid, String name, boolean primary, boolean revoked, boolean released) {}

    /** 按官网账号列出全部映射（主号在前）。不要求映射名与角色名一致，避免漏掉改过名或已停用的角色。 */
    public java.util.List<RoleMapping> mappingsOf(String owner) {
        return mappings("owner_id", owner);
    }

    public java.util.List<RoleMapping> mappingsByUuid(String profileUuid) {
        return mappings("profile_uuid", plain(profileUuid));
    }

    private static java.util.List<RoleMapping> mappings(String column, String value) {
        String sql = "SELECT m.owner_id, m.profile_uuid, m.player_name, p.lastNickname, m.main FROM ("
                + "SELECT owner_id, profile_uuid, player_name, 1 AS main FROM website_primary_profiles WHERE " + column + "=?"
                + " UNION ALL SELECT owner_id, profile_uuid, player_name, 0 AS main FROM website_alt_profiles WHERE " + column + "=?"
                + ") m LEFT JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid"
                + " ORDER BY m.main DESC, m.profile_uuid";
        try (var db = connect(); var q = db.prepareStatement(sql)) {
            q.setString(1, value);
            q.setString(2, value);
            var result = new java.util.ArrayList<RoleMapping>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    String mapped = rows.getString(3);
                    String nickname = rows.getString(4);
                    result.add(new RoleMapping(rows.getString(1), rows.getString(2),
                            nickname == null || nickname.isBlank() ? mapped : nickname, rows.getBoolean(5), isRevoked(mapped), isReleased(mapped)));
                }
            }
            return result;
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    /** 已停用（映射名为「!…」）的小号：角色名取 user_profiles.lastNickname（停用时保留）。 */
    public record LockedAlt(String name, String uuid) {}

    public java.util.List<LockedAlt> lockedAlts(String owner) {
        try (var db = connect(); var q = db.prepareStatement(
                "SELECT m.profile_uuid, p.lastNickname FROM website_alt_profiles m"
                        + " LEFT JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid"
                        + " WHERE m.owner_id=? AND m.player_name LIKE '!%' ORDER BY p.lastNickname")) {
            q.setString(1, owner);
            var result = new java.util.ArrayList<LockedAlt>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) result.add(new LockedAlt(rows.getString(2), rows.getString(1)));
            }
            return result;
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    public java.util.List<GameRole> roles(String owner) {
        try (var db = connect(); var q = db.prepareStatement(
                "SELECT p.lastNickname,p.uniqueId,m.main,p.premiumId,p.firstSeen,p.lastSeen " + OWNED + " ORDER BY m.main DESC,p.lastNickname")) {
            q.setString(1, owner);
            q.setString(2, owner);
            var result = new java.util.ArrayList<GameRole>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    var first = rows.getTimestamp(5);
                    var last = rows.getTimestamp(6);
                    var premium = rows.getString(4);
                    result.add(new GameRole(rows.getString(1), rows.getString(2), rows.getBoolean(3),
                            premium != null && !premium.isBlank(), first == null ? null : first.toInstant().toString(),
                            last == null ? null : last.toInstant().toString()));
                }
            }
            return result;
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
    }

    public void changePassword(String owner, String name, String oldPassword, String newPassword) {
        // The caller is already an authenticated site session that owns this role, so the current
        // password is optional: when supplied it is still checked, when blank it is skipped.
        if (oldPassword == null) oldPassword = "";
        if (oldPassword.length() > 128 || newPassword.length() < 8 || newPassword.length() > 128)
            throw new IllegalArgumentException("请输入 8 到 128 位新游戏密码");
        if (!oldPassword.isEmpty() && oldPassword.equals(newPassword)) throw new IllegalArgumentException("新密码与当前密码相同");
        try (var db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try (var q = db.prepareStatement("SELECT p.uniqueId,p.hashedPassword " + OWNED + " WHERE p.lastNickname=? FOR UPDATE")) {
                q.setString(1, owner);
                q.setString(2, owner);
                q.setString(3, name);
                String uuid;
                String stored;
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) throw new IllegalArgumentException("请选择本账号已开通的游戏角色");
                    uuid = rows.getString(1);
                    stored = rows.getString(2);
                    if (rows.next()) throw new IllegalStateException("角色归属有冲突，请联系管理员");
                }
                if (!oldPassword.isEmpty() && !matches(oldPassword, stored)) throw new IllegalArgumentException("当前游戏密码错误");
                if (oldPassword.isEmpty() && matches(newPassword, stored)) throw new IllegalArgumentException("新密码与当前密码相同");
                try (var update = db.prepareStatement("UPDATE user_profiles SET hashedPassword=? WHERE uniqueId=? AND hashedPassword=?")) {
                    update.setString(1, hash(newPassword));
                    update.setString(2, uuid);
                    update.setString(3, stored);
                    if (update.executeUpdate() != 1) throw new IllegalStateException("密码已变化，请重新操作");
                }
                db.commit();
            } catch (SQLException | RuntimeException error) {
                db.rollback();
                throw error;
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏密码更新失败，请稍后重试", error);
        }
    }

    private void provision(String owner, String uuid, String name, String password, boolean alt, String premium) {
        try (Connection connection = connect()) {
            // InnoDB takes shared range locks for these reads inside a SERIALIZABLE transaction.
            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            connection.setAutoCommit(false);
            try {
                writeProfile(connection, owner, uuid, name, password, alt, premium);
                connection.commit();
            } catch (SQLException | RuntimeException error) {
                connection.rollback();
                throw error;
            }
        } catch (SQLException error) {
            System.getLogger("registration-provision").log(System.Logger.Level.WARNING, "YGLogin JDBC SQLState={0}, vendorCode={1}", error.getSQLState(), error.getErrorCode());
            throw new IllegalStateException("游戏档案写入失败，请稍后重试或联系管理员", error);
        }
    }

    /** 重新开通已解绑停用的小号：必须重设游戏密码；名称须仍属于该档案（未被他人占用）。 */
    private static void reopenProfile(Connection db, String owner, String uuid, String name, String password, String premium,
                                      String table, String skinId) throws SQLException {
        if (password == null || password.length() < 8 || password.length() > 128) {
            throw new IllegalArgumentException("website_alt_profiles".equals(table)
                    ? "该小号已解绑停用，请先在官网为它重新设置 8 到 128 位独立游戏密码"
                    : "游戏登录已停用，请在官网重新设置 8 到 128 位进服密码以重新开通");
        }
        try (var q = db.prepareStatement("""
                SELECT uniqueId FROM user_profiles WHERE lastNickname=? OR REPLACE(LOWER(uniqueId),'-','')=?
                OR (? IS NOT NULL AND (REPLACE(LOWER(premiumId),'-','')=? OR REPLACE(LOWER(uniqueId),'-','')=?)) FOR UPDATE
                """)) {
            q.setString(1, name);
            q.setString(2, uuid);
            q.setString(3, premium);
            q.setString(4, premium);
            q.setString(5, premium);
            boolean self = false;
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    if (uuid.equals(plain(rows.getString(1)))) self = true;
                    else throw new IllegalStateException("角色名或正版身份已被其他游戏档案占用，请联系管理员");
                }
            }
            if (!self) throw new IllegalStateException("小号映射缺少对应游戏档案，请联系管理员");
        }
        java.util.Optional<String> conflict = nameConflict(db, uuid, name, true);
        if (conflict.isPresent()) throw new IllegalStateException(conflict.get());
        String restoreSkin = null;
        if (skinId != null && premium == null && hasSkinColumn(db)) {
            try (var q = db.prepareStatement("SELECT 1 FROM user_profiles WHERE REPLACE(LOWER(skinId),'-','')=? AND REPLACE(LOWER(uniqueId),'-','')<>? LIMIT 1")) {
                q.setString(1, skinId);
                q.setString(2, uuid);
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) restoreSkin = skinId;
                }
            }
        }
        String skinSet = hasSkinColumn(db) ? ", skinId=?" : "";
        try (var update = db.prepareStatement("UPDATE user_profiles SET hashedPassword=?, premiumId=?, lastNickname=?" + skinSet
                + " WHERE REPLACE(LOWER(uniqueId),'-','')=?")) {
            update.setString(1, hash(password));
            update.setString(2, premium);
            update.setString(3, name);
            int index = 4;
            if (!skinSet.isEmpty()) update.setString(index++, restoreSkin);
            update.setString(index, uuid);
            if (update.executeUpdate() != 1) throw new IllegalStateException("游戏档案已变化，请稍后重试");
        }
        try (var update = db.prepareStatement("UPDATE " + table + " SET player_name=? WHERE owner_id=? AND profile_uuid=?")) {
            update.setString(1, name);
            update.setString(2, owner);
            update.setString(3, uuid);
            if (update.executeUpdate() != 1) throw new IllegalStateException("小号映射已变化，请稍后重试");
        }
    }

    /**
     * 名额校验，与写入在同一个 SERIALIZABLE 事务内：锁住该账号的全部映射，并发开通时后到的会被拒绝或回滚。
     * 已经占用名额的角色（self）重新开通不受影响，超额的老账号因此不会被误伤。
     */
    private void requireSlot(Connection db, String owner, String self, boolean alt) throws SQLException {
        try (var q = db.prepareStatement("SELECT profile_uuid FROM website_primary_profiles WHERE owner_id=? FOR UPDATE")) {
            q.setString(1, owner);
            q.executeQuery().close();
        }
        int others = 0;
        try (var q = db.prepareStatement("SELECT profile_uuid, player_name FROM website_alt_profiles WHERE owner_id=? FOR UPDATE")) {
            q.setString(1, owner);
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    String uuid = plain(rows.getString(1));
                    boolean occupies = occupies(uuid, rows.getString(2));
                    if (!uuid.equals(self)) others += occupies ? 1 : 0;
                    else if (occupies) return;
                }
            }
        }
        // 主号的名额始终保留：小号最多一个；先有两个小号的老账号不能再开主号。
        if (others >= (alt ? MAX_ALTS : MAX_ALTS + 1)) throw new IllegalStateException(LIMIT_REACHED);
    }

    private boolean occupies(String uuid, String mappedName) {
        return !isReleased(mappedName) && !(isRevoked(mappedName) && freed.test(uuid));
    }

    /** 占用名额的映射（主号始终占用）。 */
    public java.util.List<RoleMapping> occupying(String owner) {
        return mappings("owner_id", owner).stream()
                .filter(role -> role.primary() || !role.released() && !(role.revoked() && freed.test(plain(role.uuid())))).toList();
    }

    /** 超过名额的官网账号（只报告，不处理）。 */
    public java.util.Map<String, java.util.List<RoleMapping>> overLimit() {
        var owners = new java.util.ArrayList<String>();
        try (var db = connect(); var q = db.prepareStatement("SELECT owner_id FROM ("
                + "SELECT owner_id FROM website_primary_profiles UNION ALL SELECT owner_id FROM website_alt_profiles) m"
                + " GROUP BY owner_id HAVING COUNT(*)>" + (MAX_ALTS + 1) + " ORDER BY owner_id"); var rows = q.executeQuery()) {
            while (rows.next()) owners.add(rows.getString(1));
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法读取", error);
        }
        var result = new java.util.LinkedHashMap<String, java.util.List<RoleMapping>>();
        for (String owner : owners) {
            var roles = occupying(owner);
            if (roles.size() > MAX_ALTS + 1) result.put(owner, roles);
        }
        return result;
    }

    private void writeProfile(Connection db, String owner, String uuid, String name, String password, boolean alt,
                                     String premium) throws SQLException {
        boolean owned;
        String table = alt ? "website_alt_profiles" : "website_primary_profiles";
        String mapping = "SELECT profile_uuid, player_name FROM " + table + " WHERE owner_id=?";
        try (var q = db.prepareStatement(alt ? mapping + " AND profile_uuid=?" : mapping)) {
            q.setString(1, owner);
            if (alt) q.setString(2, uuid);
            try (var rows = q.executeQuery()) {
                owned = rows.next();
                if (owned && isRevoked(rows.getString(2))) {
                    if (!uuid.equals(rows.getString(1))) throw new IllegalStateException("该官网账号已有其他主号");
                    requireSlot(db, owner, uuid, alt);
                    reopenProfile(db, owner, uuid, name, password, premium, table, null);
                    return;
                }
                if (owned && !(uuid.equals(rows.getString(1)) && name.equals(rows.getString(2)))) {
                    throw new IllegalStateException("该官网账号已有其他主号");
                }
            }
        }
        try (var q = db.prepareStatement("""
                SELECT uniqueId, lastNickname, premiumId FROM user_profiles WHERE lastNickname=?
                OR REPLACE(LOWER(uniqueId),'-','')=? OR REPLACE(LOWER(premiumId),'-','')=?
                OR REPLACE(LOWER(premiumId),'-','')=? OR REPLACE(LOWER(uniqueId),'-','')=?
                """)) {
            q.setString(1, name);
            q.setString(2, uuid);
            q.setString(3, uuid);
            // 正版 UUID 也不能已属于其他档案（同一正版账号只能对应一个游戏档案）
            String premiumKey = premium == null ? uuid : premium;
            q.setString(4, premiumKey);
            q.setString(5, premiumKey);
            try (var rows = q.executeQuery()) {
                if (rows.next()) {
                    if (owned && uuid.equalsIgnoreCase(rows.getString(1).replace("-", "")) && name.equals(rows.getString(2))
                            && !rows.next()) return;
                    throw new IllegalStateException("游戏档案已存在，请使用老玩家关联流程");
                }
                if (owned) throw new IllegalStateException("主号关联与游戏档案不一致，请联系管理员");
            }
        }
        requireSlot(db, owner, uuid, alt);
        if (alt && (password == null || password.length() < 8 || password.length() > 128)) {
            throw new IllegalArgumentException("请先在官网为该小号设置 8 到 128 位独立游戏密码");
        }
        try (var link = db.prepareStatement("INSERT INTO " + table + "(owner_id,profile_uuid,player_name) VALUES(?,?,?)");
             var profile = db.prepareStatement("INSERT INTO user_profiles(uniqueId,premiumId,lastNickname,hashedPassword,firstSeen) VALUES(?,?,?,?,NOW())")) {
            link.setString(1, owner);
            link.setString(2, uuid);
            link.setString(3, name);
            link.executeUpdate();
            profile.setString(1, uuid);
            // 正版：premiumId = Mojang UUID（官方角色时与 uniqueId 相同），YGLogin 据此走 Mojang 免密并跟随改名。
            profile.setString(2, premium);
            profile.setString(3, name);
            profile.setString(4, hash(password));
            profile.executeUpdate();
        }
    }

    private static String hash(String password) {
        byte[] saltBytes = new byte[16];
        RANDOM.nextBytes(saltBytes);
        String salt = HexFormat.of().formatHex(saltBytes);
        return "SHA256$" + salt + "$" + digest(password, salt);
    }

    private static boolean matches(String password, String stored) {
        if (stored == null) return false;
        var normalized = stored.replaceFirst("(?i)^\\$SHA\\$", "SHA256\\$");
        var parts = normalized.split("\\$", -1);
        if (parts.length != 3 || !parts[0].equalsIgnoreCase("SHA256")) return false;
        return MessageDigest.isEqual(digest(password, parts[1]).getBytes(StandardCharsets.US_ASCII),
                parts[2].toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    private static String digest(String password, String salt) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            var hex = HexFormat.of();
            String first = hex.formatHex(sha.digest(password.getBytes(StandardCharsets.UTF_8)));
            return hex.formatHex(sha.digest((first + salt).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
