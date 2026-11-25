package online.yudream.base.plugin.bilibilitriple.api;

import java.util.Optional;

/** Server-verified, short-lived admission evidence. No Cookie, token or cross-user lookup. */
public interface BilibiliTripleApi {
    record Evidence(String userId, String mid, String bvid, long verifiedAt, long expiresAt) { }
    boolean enabled();
    Optional<Evidence> evidence(String userId);
}
