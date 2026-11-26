package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.registrationreview.api.RegistrationRevokeListener;
import online.yudream.base.plugin.spi.core.PluginContext;
import online.yudream.plugin.qqrobot.bridge.BridgeHub;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 注册审核被撤销后，把该站点用户名下所有在线角色（主号与小号）经桥接踢下线。
 *
 * <p>角色来源：yudream-skin 中归属该用户的档案 + qqrobot 绑定记录。只踢桥接会话上报为在线的角色，
 * 单个角色/会话失败不影响其它角色，也绝不抛出——撤销已经落库，下线只是尽力而为。</p>
 */
public final class RevokeKickListener implements RegistrationRevokeListener {
    static final String SOURCE = "qqrobot";

    private final Function<Long, List<String>> roles;
    private final BiFunction<String, String, List<BridgeHub.KickDispatch>> kicker;

    public RevokeKickListener(Function<Long, List<String>> roles,
                              BiFunction<String, String, List<BridgeHub.KickDispatch>> kicker) {
        this.roles = roles;
        this.kicker = kicker;
    }

    /**
     * 在 qqrobot 启用时注册。registration-review 未加载时其 API 类不可解析，
     * 这里吞掉 LinkageError，qqrobot 照常独立运行。
     */
    public static boolean register(PluginContext context, WebsiteGameBinding website, BridgeHub bridge) {
        try {
            context.registerExtension(RegistrationRevokeListener.class,
                    new RevokeKickListener(website::siteRoles, bridge::kickOnline));
            return true;
        } catch (LinkageError | RuntimeException error) {
            System.getLogger("qqrobot").log(System.Logger.Level.INFO,
                    "registration-review 不可用，未注册撤销踢出联动: " + error);
            return false;
        }
    }

    @Override
    public Outcome onRevoked(Revocation revocation) {
        Long owner = ownerId(revocation == null ? null : revocation.userId());
        if (owner == null) {
            return new Outcome(SOURCE, List.of(), List.of("无效的用户 ID"), "");
        }
        String message = revocation.kickMessage() == null || revocation.kickMessage().isBlank()
                ? DEFAULT_KICK_MESSAGE : revocation.kickMessage();
        List<String> names;
        try {
            names = distinct(roles.apply(owner));
        } catch (RuntimeException error) {
            log("查询用户 " + owner + " 的游戏角色失败: " + error);
            return new Outcome(SOURCE, List.of(), List.of("查询游戏角色失败：" + error.getMessage()), "");
        }
        if (names.isEmpty()) {
            return new Outcome(SOURCE, List.of(), List.of(), "该用户没有游戏角色");
        }
        List<String> kicked = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (String name : names) {
            try {
                for (BridgeHub.KickDispatch dispatch : kicker.apply(name, message)) {
                    if (dispatch.sent()) kicked.add(dispatch.target());
                    else failed.add(dispatch.target() + "：" + dispatch.error());
                }
            } catch (RuntimeException error) {
                failed.add(name + "：" + error.getClass().getSimpleName());
            }
        }
        if (!kicked.isEmpty() || !failed.isEmpty()) {
            log("撤销审核踢出 user=" + owner + " roles=" + names + " kicked=" + kicked + " failed=" + failed);
        }
        return new Outcome(SOURCE, kicked, failed,
                kicked.isEmpty() && failed.isEmpty() ? "角色当前不在线：" + String.join("、", names) : "");
    }

    private static List<String> distinct(List<String> names) {
        Map<String, String> unique = new LinkedHashMap<>();
        if (names != null) {
            for (String name : names) {
                if (name != null && !name.isBlank()) unique.putIfAbsent(name.strip().toLowerCase(Locale.ROOT), name.strip());
            }
        }
        return List.copyOf(unique.values());
    }

    private static Long ownerId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    private static void log(String message) {
        System.getLogger("qqrobot").log(System.Logger.Level.INFO, message);
    }
}
