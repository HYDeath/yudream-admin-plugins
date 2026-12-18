package online.yudream.plugin.qqrobot.domain;

import java.util.List;
import java.util.Map;

/**
 * 绑定设置。字段与 QqRobot 后台「绑定设置」页一一对应；
 * 服务端只消费生效值，不直接读写文档。
 */
public record BindSettings(
        String bindMode,
        List<String> forcedServers,
        int accountsPerSocial,
        int codeTtlMinutes,
        int codeLength,
        boolean allowUnbind,
        boolean noKeywordMode,
        boolean forbidChinese,
        String commonPrefix,
        String codeCharset,
        String bindKeyword,
        String unbindKeyword,
        String unboundKickMessage,
        String bindSuccessMessage,
        String bindFailMessage,
        String unbindSuccessMessage,
        String unbindFailMessage,
        List<String> bindSuccessCommands,
        boolean autoUnbindOnGroupLeave,
        boolean renameOnBindSuccess,
        boolean preventUserRename,
        boolean ignoreAlreadyBoundName,
        boolean ignoreGroupOwner,
        boolean ignoreGroupAdmins,
        List<String> ignoredPermissionGroups,
        String groupLeaveMode,
        boolean groupEntryRequired,
        String groupEntryUnlinked,
        String groupEntryUnlinkedUntil,
        long groupEntrySince
) {
    /** 每个官网账号 / QQ 的游戏 ID 上限，主号包含在内。 */
    public static final int MAX_GAME_IDS = 2;
    /** 开启「在群内才能进服」后，从未关联过 QQ 群的老玩家：未选择 / 立即限制 / 宽限到指定日期 / 照常进服。 */
    public static final String UNLINKED_UNSET = "";
    public static final String UNLINKED_BLOCK = "block";
    public static final String UNLINKED_UNTIL = "until";
    public static final String UNLINKED_ALLOW = "allow";

    public static final String MODE_DUAL = "dual";
    public static final String MODE_TRUST = "trust";
    /** 退群处理：不处理 / 只通知管理员（默认）/ 停用游戏登录。 */
    public static final String LEAVE_OFF = "off";
    public static final String LEAVE_NOTIFY = "notify";
    public static final String LEAVE_LOCK = "lock";

    public boolean restrictChineseNames() {
        return MODE_TRUST.equals(bindMode) && forbidChinese;
    }

    /** Backward-compatible constructor for stored/test configurations created before group rules existed. */
    public BindSettings(String bindMode, List<String> forcedServers, int accountsPerSocial, int codeTtlMinutes,
                        int codeLength, boolean allowUnbind, boolean noKeywordMode, boolean forbidChinese,
                        String commonPrefix, String codeCharset, String bindKeyword, String unbindKeyword,
                        String unboundKickMessage, String bindSuccessMessage, String bindFailMessage,
                        String unbindSuccessMessage, String unbindFailMessage, List<String> bindSuccessCommands) {
        this(bindMode, forcedServers, accountsPerSocial, codeTtlMinutes, codeLength, allowUnbind,
                noKeywordMode, forbidChinese, commonPrefix, codeCharset, bindKeyword, unbindKeyword,
                unboundKickMessage, bindSuccessMessage, bindFailMessage, unbindSuccessMessage,
                unbindFailMessage, bindSuccessCommands, false, true, true, true, true, true, List.of(), LEAVE_NOTIFY,
                false, UNLINKED_UNSET, "", 0L);
    }

    public static BindSettings defaults() {
        return new BindSettings(
                MODE_DUAL,
                List.of(),
                2,
                5,
                4,
                false,
                true,
                true,
                "",
                "numeric",
                "绑定",
                "解绑",
                "&8[&c!&8] &c你还没有绑定社交账号，无法进入本服务器。",
                "&8[&a!&8] &f绑定 &a#account &f成功，欢迎进入服务器！",
                "&8[&c!&8] &c绑定失败：#why",
                "&8[&a!&8] &f已解除绑定。",
                "&8[&c!&8] &c解绑失败：#why",
                List.of()
        );
    }

    public BindSettings normalized() {
        String mode = MODE_TRUST.equals(bindMode) ? MODE_TRUST : MODE_DUAL;
        int perSocial = Math.max(1, Math.min(MAX_GAME_IDS, accountsPerSocial));
        int ttl = Math.max(1, Math.min(120, codeTtlMinutes));
        int length = Math.max(4, Math.min(12, codeLength));
        String charset = "alnum".equals(codeCharset) ? "alnum" : "numeric";
        return new BindSettings(
                mode,
                forcedServers == null ? List.of() : forcedServers.stream().filter(s -> s != null && !s.isBlank()).distinct().toList(),
                perSocial, ttl, length, allowUnbind, noKeywordMode, forbidChinese,
                text(commonPrefix), charset,
                textOr(bindKeyword, "绑定"), textOr(unbindKeyword, "解绑"),
                textOr(unboundKickMessage, defaults().unboundKickMessage()),
                textOr(bindSuccessMessage, defaults().bindSuccessMessage()),
                textOr(bindFailMessage, defaults().bindFailMessage()),
                textOr(unbindSuccessMessage, defaults().unbindSuccessMessage()),
                textOr(unbindFailMessage, defaults().unbindFailMessage()),
                bindSuccessCommands == null ? List.of() : bindSuccessCommands.stream()
                        .filter(command -> command != null && !command.isBlank())
                        .map(String::trim).limit(20).toList(),
                // 旧开关只保留为「是否停用」的镜像；单独打开它不会开启停用。
                LEAVE_LOCK.equals(leaveMode()),
                renameOnBindSuccess,
                preventUserRename,
                ignoreAlreadyBoundName,
                ignoreGroupOwner,
                ignoreGroupAdmins,
                ignoredPermissionGroups == null ? List.of() : ignoredPermissionGroups.stream()
                        .filter(value -> value != null && !value.isBlank())
                        .map(String::trim).distinct().limit(50).toList(),
                leaveMode(),
                groupEntryRequired,
                unlinkedMode(),
                UNLINKED_UNTIL.equals(unlinkedMode()) ? groupEntryUnlinkedUntil.trim() : "",
                groupEntryRequired ? Math.max(0, groupEntrySince) : 0L
        );
    }

    /** 宽限日期无效时按未选择处理，不会变成长期放行。 */
    private String unlinkedMode() {
        if (UNLINKED_BLOCK.equals(groupEntryUnlinked) || UNLINKED_ALLOW.equals(groupEntryUnlinked)) return groupEntryUnlinked;
        if (!UNLINKED_UNTIL.equals(groupEntryUnlinked) || groupEntryUnlinkedUntil == null) return UNLINKED_UNSET;
        try {
            java.time.LocalDate.parse(groupEntryUnlinkedUntil.trim());
            return UNLINKED_UNTIL;
        } catch (java.time.format.DateTimeParseException error) {
            return UNLINKED_UNSET;
        }
    }

    public BindSettings withGroupEntrySince(long since) {
        return new BindSettings(bindMode, forcedServers, accountsPerSocial, codeTtlMinutes, codeLength, allowUnbind, noKeywordMode,
                forbidChinese, commonPrefix, codeCharset, bindKeyword, unbindKeyword, unboundKickMessage, bindSuccessMessage,
                bindFailMessage, unbindSuccessMessage, unbindFailMessage, bindSuccessCommands, autoUnbindOnGroupLeave,
                renameOnBindSuccess, preventUserRename, ignoreAlreadyBoundName, ignoreGroupOwner, ignoreGroupAdmins,
                ignoredPermissionGroups, groupLeaveMode, groupEntryRequired, groupEntryUnlinked, groupEntryUnlinkedUntil, since);
    }

    private String leaveMode() {
        return LEAVE_LOCK.equals(groupLeaveMode) || LEAVE_OFF.equals(groupLeaveMode) ? groupLeaveMode : LEAVE_NOTIFY;
    }

    public boolean isForced(String serverId) {
        return forcedServers != null && forcedServers.contains(serverId);
    }

    public Map<String, Object> toDocument() {
        BindSettings value = normalized();
        return Map.ofEntries(
                Map.entry("bindMode", value.bindMode()),
                Map.entry("forcedServers", value.forcedServers()),
                Map.entry("accountsPerSocial", value.accountsPerSocial()),
                Map.entry("codeTtlMinutes", value.codeTtlMinutes()),
                Map.entry("codeLength", value.codeLength()),
                Map.entry("allowUnbind", value.allowUnbind()),
                Map.entry("noKeywordMode", value.noKeywordMode()),
                Map.entry("forbidChinese", value.forbidChinese()),
                Map.entry("commonPrefix", value.commonPrefix()),
                Map.entry("codeCharset", value.codeCharset()),
                Map.entry("bindKeyword", value.bindKeyword()),
                Map.entry("unbindKeyword", value.unbindKeyword()),
                Map.entry("unboundKickMessage", value.unboundKickMessage()),
                Map.entry("bindSuccessMessage", value.bindSuccessMessage()),
                Map.entry("bindFailMessage", value.bindFailMessage()),
                Map.entry("unbindSuccessMessage", value.unbindSuccessMessage()),
                Map.entry("unbindFailMessage", value.unbindFailMessage()),
                Map.entry("bindSuccessCommands", value.bindSuccessCommands()),
                Map.entry("autoUnbindOnGroupLeave", value.autoUnbindOnGroupLeave()),
                Map.entry("renameOnBindSuccess", value.renameOnBindSuccess()),
                Map.entry("preventUserRename", value.preventUserRename()),
                Map.entry("ignoreAlreadyBoundName", value.ignoreAlreadyBoundName()),
                Map.entry("ignoreGroupOwner", value.ignoreGroupOwner()),
                Map.entry("ignoreGroupAdmins", value.ignoreGroupAdmins()),
                Map.entry("ignoredPermissionGroups", value.ignoredPermissionGroups()),
                Map.entry("groupLeaveMode", value.groupLeaveMode()),
                Map.entry("groupEntryRequired", value.groupEntryRequired()),
                Map.entry("groupEntryUnlinked", value.groupEntryUnlinked()),
                Map.entry("groupEntryUnlinkedUntil", value.groupEntryUnlinkedUntil()),
                Map.entry("groupEntrySince", value.groupEntrySince())
        );
    }

    public static BindSettings fromDocument(Map<String, Object> document) {
        BindSettings base = defaults();
        if (document == null) {
            return base;
        }
        return new BindSettings(
                string(document, "bindMode", base.bindMode()),
                list(document, "forcedServers"),
                integer(document, "accountsPerSocial", base.accountsPerSocial()),
                integer(document, "codeTtlMinutes", base.codeTtlMinutes()),
                integer(document, "codeLength", base.codeLength()),
                bool(document, "allowUnbind", base.allowUnbind()),
                bool(document, "noKeywordMode", base.noKeywordMode()),
                bool(document, "forbidChinese", base.forbidChinese()),
                string(document, "commonPrefix", base.commonPrefix()),
                string(document, "codeCharset", base.codeCharset()),
                string(document, "bindKeyword", base.bindKeyword()),
                string(document, "unbindKeyword", base.unbindKeyword()),
                string(document, "unboundKickMessage", base.unboundKickMessage()),
                string(document, "bindSuccessMessage", base.bindSuccessMessage()),
                string(document, "bindFailMessage", base.bindFailMessage()),
                string(document, "unbindSuccessMessage", base.unbindSuccessMessage()),
                string(document, "unbindFailMessage", base.unbindFailMessage()),
                list(document, "bindSuccessCommands"),
                bool(document, "autoUnbindOnGroupLeave", base.autoUnbindOnGroupLeave()),
                bool(document, "renameOnBindSuccess", base.renameOnBindSuccess()),
                bool(document, "preventUserRename", base.preventUserRename()),
                bool(document, "ignoreAlreadyBoundName", base.ignoreAlreadyBoundName()),
                bool(document, "ignoreGroupOwner", base.ignoreGroupOwner()),
                bool(document, "ignoreGroupAdmins", base.ignoreGroupAdmins()),
                list(document, "ignoredPermissionGroups"),
                string(document, "groupLeaveMode", base.groupLeaveMode()),
                bool(document, "groupEntryRequired", false),
                string(document, "groupEntryUnlinked", UNLINKED_UNSET),
                string(document, "groupEntryUnlinkedUntil", ""),
                document.get("groupEntrySince") instanceof Number since ? since.longValue() : 0L
        ).normalized();
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String string(Map<String, Object> document, String key, String fallback) {
        Object value = document.get(key);
        return value == null ? fallback : String.valueOf(value);
    }

    private static int integer(Map<String, Object> document, String key, int fallback) {
        Object value = document.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static boolean bool(Map<String, Object> document, String key, boolean fallback) {
        Object value = document.get(key);
        return value instanceof Boolean flag ? flag : value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private static List<String> list(Map<String, Object> document, String key) {
        Object value = document.get(key);
        if (value instanceof List<?> items) {
            return items.stream().filter(item -> item != null).map(String::valueOf).toList();
        }
        return List.of();
    }
}
