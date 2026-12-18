package online.yudream.plugin.qqrobot.application.service;

import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;
import online.yudream.base.plugin.spi.system.user.PluginUserService;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 宿主用户服务加上「刚用验证码关联、还能自行解除」的群身份：这段时间关联只记在本插件，
 * 但本插件的查询、绑定等群内指令要立即认得。其余方法原样转给宿主。
 */
public final class LinkedUsers {
    private LinkedUsers() { }

    public static PluginUserService overlay(PluginUserService host, java.util.function.Supplier<QqLinkService> links) {
        return (PluginUserService) Proxy.newProxyInstance(PluginUserService.class.getClassLoader(),
                new Class<?>[]{PluginUserService.class}, (self, method, args) -> {
            var current = links.get();
            if (current != null) {
                switch (method.getName()) {
                    case "findByMessagingIdentity" -> {
                        var identity = (PluginMessagingIdentity) args[0];
                        Optional<PluginUserProfile> found = host.findByMessagingIdentity(identity);
                        return found.isPresent() ? found : current.pendingOwner(identity).flatMap(host::findById);
                    }
                    case "listMessagingIdentities" -> {
                        List<PluginMessagingIdentity> all = new ArrayList<>(host.listMessagingIdentities((Long) args[0]));
                        for (var pending : current.pendingIdentities((Long) args[0])) {
                            if (all.stream().noneMatch(stored -> WebsiteGameBinding.sameMessagingIdentity(stored, pending))) all.add(pending);
                        }
                        return List.copyOf(all);
                    }
                    case "bindMessagingIdentityOnce" -> {
                        var taken = current.pendingOwner((PluginMessagingIdentity) args[1]);
                        if (taken.isPresent() && !taken.get().equals(args[0])) throw new IllegalStateException("该消息身份已被其他用户绑定");
                    }
                    default -> { }
                }
            }
            try {
                return method.invoke(host, args);
            } catch (InvocationTargetException error) {
                throw error.getCause();
            }
        });
    }
}
