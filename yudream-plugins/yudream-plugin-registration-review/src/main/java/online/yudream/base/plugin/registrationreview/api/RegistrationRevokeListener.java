package online.yudream.base.plugin.registrationreview.api;

import java.util.List;

/**
 * 审核撤销扩展点：管理员撤销已通过的注册审核并落库后，按优先级同步回调。
 *
 * <p>典型实现是桥接插件把该用户名下所有在线角色（主号与小号）踢下线。
 * 回调发生在撤销提交之后，抛出异常或返回失败都不会回滚撤销，只会写进撤销响应。
 * 通过 {@code context.registerExtension(RegistrationRevokeListener.class, impl)} 注册。</p>
 */
public interface RegistrationRevokeListener {
    String DEFAULT_KICK_MESSAGE = "你的注册审核已被撤销，请联系管理员";

    /** userId 为站点用户长 ID 的十进制字符串。 */
    record Revocation(String applicationId, String userId, String reason, String kickMessage) {
    }

    /**
     * @param source 贡献方标识，便于在响应中定位
     * @param kicked 已下发踢出的会话，形如 {@code 角色@服务器}
     * @param failed 下发失败的条目及原因
     * @param detail 补充说明（如「角色当前不在线」）
     */
    record Outcome(String source, List<String> kicked, List<String> failed, String detail) {
        public Outcome {
            source = source == null ? "" : source;
            kicked = kicked == null ? List.of() : List.copyOf(kicked);
            failed = failed == null ? List.of() : List.copyOf(failed);
            detail = detail == null ? "" : detail;
        }
    }

    Outcome onRevoked(Revocation revocation);
}
