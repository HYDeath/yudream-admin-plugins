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
}
