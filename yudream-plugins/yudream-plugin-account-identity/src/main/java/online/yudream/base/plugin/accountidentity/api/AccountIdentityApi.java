package online.yudream.base.plugin.accountidentity.api;

import java.util.List;
import java.util.Optional;

/** Stable cross-plugin identity contract. */
public interface AccountIdentityApi {
    record IdentityLink(String id, String userId, String type, String provider,
                        String externalId, String label, String source,
                        String status, long createdAt) {}

    record Claim(String code, String userId, long expiresAt) {}

    Optional<String> findUserId(String type, String provider, String externalId);

    List<IdentityLink> list(String userId);

    IdentityLink link(String userId, String type, String provider, String externalId,
                      String label, String source);

    Claim issueClaim(String userId, long ttlSeconds);

    IdentityLink consumeClaim(String code, String type, String provider, String externalId,
                              String label, String source);

    /**
     * 0.1.2：登记正版身份（official-minecraft / mojang），启动器据此判断正版账号是否已开通。调用方须先核对过官方 UUID。
     * 幂等；已释放（RELEASED）的可重新登记，管理员撤销（REVOKED）或已属于其他用户的抛 IllegalStateException。
     */
    IdentityLink upsertOfficial(String userId, String officialUuid, String name, String source);

    /** 0.1.2：玩家不再使用该正版身份，标记为 RELEASED。只动该用户名下生效中的关联，管理员撤销过的保持原样。 */
    void releaseOfficial(String userId, String officialUuid);

    /** 0.1.3：正版改名后更新显示名（须已向官方核对）。只改该用户名下生效中的关联，已释放、已撤销或属于别人的保持原样。 */
    void renameOfficial(String userId, String officialUuid, String name);
}
