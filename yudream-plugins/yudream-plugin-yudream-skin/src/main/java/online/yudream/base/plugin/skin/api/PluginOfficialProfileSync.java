package online.yudream.base.plugin.skin.api;

import java.util.Optional;

/**
 * 正版角色档案同步扩展点（Microsoft 登录 / 正版改名）。
 *
 * <p>其他插件实现本接口并通过
 * {@code PluginContext.registerExtension(PluginOfficialProfileSync.class, sync)} 注册。
 * yudream-skin 在官方链路（Microsoft OAuth / 启动器会话 / 官方公开档案）验证到正版角色后调用：
 * 首次绑定、定时续签、Microsoft 登录、YGLogin 改名回推都会触发。</p>
 *
 * <h2>语义</h2>
 * <ul>
 *   <li>官方 UUID 是角色不变主键，任何实现都不得因改名改动 UUID；</li>
 *   <li>{@link #renameConflict} 只读核对：返回中文原因表示新名称与他人档案冲突，
 *       yudream-skin 会标记冲突且<b>不改动任何一方的名称</b>；抛异常同样中止本轮（fail-closed）；</li>
 *   <li>全部实现都未报告冲突后，yudream-skin 逐个调用 {@link #apply}，再落库自身角色名与绑定快照；
 *       apply 必须幂等（同一 change 可被重复投递），失败抛异常即可，下一轮同步会重试；</li>
 *   <li>首次绑定时 previousName 为 null。</li>
 * </ul>
 */
public interface PluginOfficialProfileSync {

    /**
     * @param ownerId      站点用户主键（string）
     * @param officialUuid 官方 profile UUID（32 位小写无连字符，永不变化）
     * @param previousName 站点记录的上一个官方角色名；首次绑定为 null
     * @param currentName  官方当前角色名（已由官方链路验证）
     */
    record OfficialProfileChange(String ownerId, String officialUuid, String previousName, String currentName) {

        public boolean renamed() {
            return previousName != null && !previousName.equals(currentName);
        }
    }

    /** 只读冲突核对；返回非空即阻止本次改名/绑定。 */
    Optional<String> renameConflict(OfficialProfileChange change);

    /** 写入本插件的正版标识与当前名称（幂等）。 */
    void apply(OfficialProfileChange change);

    /**
     * 正版绑定解除或停用（官方 UUID 不再属于该用户）；默认无操作。
     * 实现抛出异常时，用户主动解绑会被拒绝（皮肤角色与外部档案都保持原状）。
     */
    default void released(String ownerId, String officialUuid) {
    }

    /** 该官方 UUID 已关联到 owner 名下另一个（非官方 UUID 的）角色时返回其 UUID（例如离线角色已转正版）；默认无。 */
    default Optional<String> linkedRoleUuid(String ownerId, String officialUuid) {
        return Optional.empty();
    }

    /**
     * 1.8.3：没有微软绑定的正版角色（官网开通、旧站迁移）由保存游戏档案的一方核对改名。实现须自己向官方核对当前名，
     * 返回 {officialUuid, name, officialName, renamed, conflict}；该官方 UUID 不归本实现管时返回空（默认）。
     */
    default Optional<java.util.Map<String, Object>> refreshLinked(String officialUuid) {
        return Optional.empty();
    }

    /** owner 的离线角色 roleUuid 能否承载该正版身份（离线转正版，进服 UUID 不变）；默认不能。 */
    default boolean canAttach(String ownerId, String officialUuid, String roleUuid) {
        return false;
    }
}
