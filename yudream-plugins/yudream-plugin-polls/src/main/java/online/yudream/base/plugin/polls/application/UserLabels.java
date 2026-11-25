package online.yudream.base.plugin.polls.application;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import online.yudream.base.plugin.spi.system.FrameworkServices;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;

/**
 * 用户展示名解析。
 *
 * <p>插件文档里只存 userId，展示名在读取时解析，这样用户改昵称后历史数据自动跟随，
 * 也不必把昵称冗余进每一条票根。宿主查不到用户时回退为「用户 {id}」，
 * 不抛异常——历史票根可能指向已删除账号。</p>
 *
 * <p>按请求做小容量缓存，避免列表页对同一批用户反复查询宿主。</p>
 */
public final class UserLabels {
    private final FrameworkServices framework;

    public UserLabels(FrameworkServices framework) {
        this.framework = framework;
    }

    /** 解析展示名；解析不到时返回「用户 {id}」。 */
    public String label(String userId) {
        if (userId == null || userId.isBlank()) {
            return "";
        }
        String key = userId.trim();
        Optional<PluginUserProfile> profile = lookup(key);
        return profile.map(UserLabels::displayName)
                .filter(name -> !name.isBlank())
                .orElse("用户 " + key);
    }

    /** 批量解析：一次读取会话内需要的全部展示名。 */
    public Map<String, String> labels(Iterable<String> userIds) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (String userId : userIds) {
            if (userId != null && !userId.isBlank() && !labels.containsKey(userId)) {
                labels.put(userId, label(userId));
            }
        }
        return labels;
    }

    private Optional<PluginUserProfile> lookup(String userId) {
        Long id = parse(userId);
        if (id == null) {
            return Optional.empty();
        }
        try {
            return framework.users().findById(id);
        }
        catch (RuntimeException e) {
            // 宿主用户服务异常不应让整个投票列表失败
            return Optional.empty();
        }
    }

    private static String displayName(PluginUserProfile profile) {
        if (profile.nickname() != null && !profile.nickname().isBlank()) {
            return profile.nickname();
        }
        return profile.username() == null ? "" : profile.username();
    }

    private static Long parse(String value) {
        try {
            return Long.parseLong(value.trim());
        }
        catch (NumberFormatException e) {
            return null;
        }
    }
}
