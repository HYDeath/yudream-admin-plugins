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
import java.util.Properties;

/** Access to the game login database through verified website ownership mappings. */
public final class YgLoginProfiles {
    private static final SecureRandom RANDOM = new SecureRandom();

    public void create(String owner, String uuid, String name, String password) {
        provision(owner, uuid, name, password, false);
    }

    public void provisionAlt(String owner, String uuid, String name, String password) {
        provision(owner, uuid, name, password, true);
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
                return rows.next();
            }
        } catch (SQLException error) {
            throw new IllegalStateException("游戏档案暂时无法核对，请稍后重试", error);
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

    private static final String OWNED = """
            FROM (
                SELECT profile_uuid, player_name, 1 AS main FROM website_primary_profiles WHERE owner_id=?
                UNION ALL
                SELECT profile_uuid, player_name, 0 AS main FROM website_alt_profiles WHERE owner_id=?
            ) m JOIN user_profiles p ON REPLACE(LOWER(p.uniqueId),'-','')=m.profile_uuid
            AND p.lastNickname=m.player_name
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

    public record GameRole(String name, String uuid, boolean primary, boolean premium, String firstSeen, String lastSeen) {}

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
        if (oldPassword.isEmpty() || oldPassword.length() > 128 || newPassword.length() < 8 || newPassword.length() > 128)
            throw new IllegalArgumentException("请输入当前游戏密码，以及 8 到 128 位新游戏密码");
        if (oldPassword.equals(newPassword)) throw new IllegalArgumentException("新密码与当前密码相同");
        try (var db = connect()) {
            db.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            db.setAutoCommit(false);
            try (var q = db.prepareStatement("SELECT p.uniqueId,p.hashedPassword " + OWNED + " WHERE m.player_name=? FOR UPDATE")) {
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
                if (!matches(oldPassword, stored)) throw new IllegalArgumentException("当前游戏密码错误");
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

    private void provision(String owner, String uuid, String name, String password, boolean alt) {
        try (Connection connection = connect()) {
            // InnoDB takes shared range locks for these reads inside a SERIALIZABLE transaction.
            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            connection.setAutoCommit(false);
            try {
                writeProfile(connection, owner, uuid, name, password, alt);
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

    private static void writeProfile(Connection db, String owner, String uuid, String name, String password, boolean alt) throws SQLException {
        boolean owned;
        String table = alt ? "website_alt_profiles" : "website_primary_profiles";
        String mapping = "SELECT profile_uuid, player_name FROM " + table + " WHERE owner_id=?";
        try (var q = db.prepareStatement(alt ? mapping + " AND profile_uuid=?" : mapping)) {
            q.setString(1, owner);
            if (alt) q.setString(2, uuid);
            try (var rows = q.executeQuery()) {
                owned = rows.next();
                if (owned && !(uuid.equals(rows.getString(1)) && name.equals(rows.getString(2)))) {
                    throw new IllegalStateException("该官网账号已有其他主号");
                }
            }
        }
        try (var q = db.prepareStatement("""
                SELECT uniqueId, lastNickname, premiumId FROM user_profiles WHERE lastNickname=?
                OR REPLACE(LOWER(uniqueId),'-','')=? OR REPLACE(LOWER(premiumId),'-','')=?
                """)) {
            q.setString(1, name);
            q.setString(2, uuid);
            q.setString(3, uuid);
            try (var rows = q.executeQuery()) {
                if (rows.next()) {
                    if (owned && uuid.equalsIgnoreCase(rows.getString(1).replace("-", "")) && name.equals(rows.getString(2))
                            && !rows.next()) return;
                    throw new IllegalStateException("游戏档案已存在，请使用老玩家关联流程");
                }
                if (owned) throw new IllegalStateException("主号关联与游戏档案不一致，请联系管理员");
            }
        }
        if (alt && (password == null || password.length() < 8 || password.length() > 128)) {
            throw new IllegalArgumentException("请先在官网为该小号设置 8 到 128 位独立游戏密码");
        }
        try (var link = db.prepareStatement("INSERT INTO " + table + "(owner_id,profile_uuid,player_name) VALUES(?,?,?)");
             var profile = db.prepareStatement("INSERT INTO user_profiles(uniqueId,lastNickname,hashedPassword,firstSeen) VALUES(?,?,?,NOW())")) {
            link.setString(1, owner);
            link.setString(2, uuid);
            link.setString(3, name);
            link.executeUpdate();
            profile.setString(1, uuid);
            profile.setString(2, name);
            profile.setString(3, hash(password));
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
