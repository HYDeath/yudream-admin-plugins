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
}
