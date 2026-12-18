package online.yudream.base.plugin.skin.api;

import java.util.Optional;

/**
 * 角色名释放守卫扩展点。
 *
 * <p>其他插件实现本接口并通过
 * {@code PluginContext.registerExtension(PluginSkinPlayerReleaseGuard.class, guard)} 注册；
 * yudream-skin 在<b>删除角色</b>或<b>修改角色名</b>（都会释放原角色名）落库之前逐个询问。</p>
 *
 * <h2>语义</h2>
 * <ul>
 *   <li>返回非空中文原因即拒绝本次操作，HTTP 返回 409，原因原样展示给用户；</li>
 *   <li>返回空表示本插件不阻止；没有任何守卫时照常删除/改名；</li>
 *   <li>守卫抛出异常时 fail-closed：拒绝操作并返回 503，不吞掉外部状态核对失败；</li>
 *   <li>守卫只做只读核对，不得在回调里修改外部状态。</li>
 * </ul>
 */
public interface PluginSkinPlayerReleaseGuard {

    /**
     * @param profile 即将被删除或改名的角色（改名时为改名前的角色）
     * @return 阻止原因；为空表示允许
     */
    Optional<String> releaseBlockedReason(PluginSkinProfile profile);

    /** 该角色是否已让出「每个账号两个游戏 ID」的名额（例如已解绑停用的小号）；默认仍占用。 */
    default boolean slotFreed(PluginSkinProfile profile) {
        return false;
    }
}
