package online.yudream.base.plugin.externalauthqq.api;

import java.util.Optional;
import online.yudream.base.plugin.spi.system.user.PluginUserProfile;

/** 仅允许相同 QQ 应用作用域内的 OpenID 查询，不按昵称或群申请答案匹配账号。 */
public interface QqOAuthIdentityApi {
    Optional<PluginUserProfile> findUser(String appId, String openId);

    /** 该官网账号 QQ 登录时取到的 unionid 是否与给定值相同；未开启比对、未重新登录过或没有权限时为空。 */
    default Optional<Boolean> unionIdMatches(Long userId, String unionId) {
        return Optional.empty();
    }

    /** 用这个 unionid（同一 QQ 在互联各应用与关联机器人中的统一标识）登录过官网的账号；查询出错时抛异常。 */
    default Optional<Long> findUserIdByUnionId(String unionId) {
        return Optional.empty();
    }
}
