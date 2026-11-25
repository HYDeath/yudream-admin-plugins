package online.yudream.base.plugin.accountidentity.migration;

import online.yudream.base.plugin.accountidentity.api.AccountIdentityApi.IdentityLink;
import online.yudream.base.plugin.accountidentity.application.IdentityService;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Maps legacy website/yglogin rows to host users before writing identity links. */
public final class LegacyMigrationService {
    private final IdentityService identities;
    private final PluginUserService users;

    public LegacyMigrationService(IdentityService identities, PluginUserService users) {
        this.identities = identities;
        this.users = users;
    }

    public Map<String, Object> preview(List<Map<String, Object>> rows) {
        return run(rows, false);
    }

    public Map<String, Object> importRows(List<Map<String, Object>> rows) {
        return run(rows, true);
    }

    private Map<String, Object> run(List<Map<String, Object>> rows, boolean write) {
        if (rows == null || rows.size() > 1000) throw new IllegalArgumentException("单次最多迁移 1000 条旧记录");
        int matched = 0;
        int linked = 0;
        int existing = 0;
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (int index = 0; index < rows.size(); index++) {
            Map<String, Object> row = rows.get(index);
            try {
                String qq = text(row, "real_qq", "qq");
                Optional<PluginUserProfile> profile = qq.isBlank() ? Optional.empty() : users.findByQq(qq);
                if (profile.isEmpty()) {
                    conflicts.add(issue(index, "找不到宿主用户 QQ 归属，未导入", row));
                    continue;
                }
                String userId = String.valueOf(profile.get().id());
                matched++;
                List<Map<String, Object>> candidates = candidates(row, userId);
                int rowLinks = 0;
                for (Map<String, Object> candidate : candidates) {
                    String type = String.valueOf(candidate.get("type"));
                    String provider = String.valueOf(candidate.get("provider"));
                    String externalId = String.valueOf(candidate.get("externalId"));
                    Optional<String> owner = identities.findUserId(type, provider, externalId);
                    if (owner.isPresent() && !userId.equals(owner.get())) {
                        conflicts.add(issue(index, "身份已属于其他宿主用户", candidate));
                        continue;
                    }
                    if (owner.isPresent()) {
                        existing++;
                        rowLinks++;
                    } else if (write) {
                        identities.link(userId, type, provider, externalId,
                                String.valueOf(candidate.getOrDefault("label", "")), "legacy-migration");
                        linked++;
                        rowLinks++;
                    }
                }
                if (rowLinks == 0) conflicts.add(issue(index, "旧记录没有可迁移的身份字段", row));
            } catch (RuntimeException error) {
                conflicts.add(issue(index, String.valueOf(error.getMessage()), row));
            }
        }
        return Map.of("matchedUsers", matched, "linked", linked, "existing", existing,
                "conflicts", conflicts, "write", write);
    }

    private List<Map<String, Object>> candidates(Map<String, Object> row, String userId) {
        List<Map<String, Object>> candidates = new ArrayList<>();
        add(candidates, "qq", "legacy-qq", text(row, "real_qq", "qq"), "QQ " + userId);
        add(candidates, "qq", "qq-oauth", text(row, "qq_openid", "openid"), "QQ OAuth " + userId);
        add(candidates, "offline-profile", "yglogin", text(row, "uniqueId", "unique_id"), text(row, "mc_id", "name"));
        add(candidates, "official-minecraft", "mojang", text(row, "premiumId", "premium_id"), text(row, "mc_id", "name"));
        add(candidates, "bilibili", "bilibili", text(row, "bilibiliUid", "bilibili_uid"), text(row, "bilibiliName", "bilibili_name"));
        return candidates;
    }

    private static void add(List<Map<String, Object>> target, String type, String provider, String value, String label) {
        if (value == null || value.isBlank() || "null".equalsIgnoreCase(value)) return;
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("provider", provider);
        item.put("externalId", value.trim());
        item.put("label", label == null ? "" : label.trim());
        target.add(item);
    }

    private static String text(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            Object value = row.get(key);
            if (value != null && !String.valueOf(value).isBlank() && !"null".equalsIgnoreCase(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private static Map<String, Object> issue(int index, String message, Map<String, Object> data) {
        Map<String, Object> issue = new LinkedHashMap<>();
        issue.put("row", index);
        issue.put("message", message);
        issue.put("data", data);
        return issue;
    }
}
