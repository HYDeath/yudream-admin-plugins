package online.yudream.plugin.qqrobot.api;

import java.util.List;
import java.util.Map;
import online.yudream.base.plugin.spi.system.user.PluginMessagingIdentity;

/**
 * 入群申请核对（供 qqbot-automation 调用；只用 JDK 与 SPI 类型，便于反射调用）。
 */
public interface QqJoinAdmissionApi {
    /**
     * 返回 {@code outcome}（APPROVE / REJECT / IGNORED）与 {@code reason}（拒绝时给申请人看的中文原因）。
     * IGNORED 表示留给群管理员处理：reason 为空是该群没有在 QQ 机器人里配置并启用；reason 不为空是该群设为只通过不拒绝，
     * 内容是没有放行的原因，只用于日志，不要发给申请人。官网账号暂时查不到时抛异常，调用方应稍后重试，不得放行。
     *
     * @param answers 申请人填写的验证消息或问题答案，不含题目
     */
    default Map<String, String> decide(PluginMessagingIdentity identity, String nickname, List<String> answers, long appliedAt) {
        return decide(identity, nickname, answers, appliedAt, "");
    }

    /** @param unionOpenid 申请事件里的 union_openid（用户统一标识），没有时为空串；与 QQ 登录的 unionid 相同即认出本人，不用验证码 */
    Map<String, String> decide(PluginMessagingIdentity identity, String nickname, List<String> answers, long appliedAt, String unionOpenid);
}
