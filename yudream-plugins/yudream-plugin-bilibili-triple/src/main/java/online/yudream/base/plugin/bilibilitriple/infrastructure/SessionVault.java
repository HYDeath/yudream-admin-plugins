package online.yudream.base.plugin.bilibilitriple.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import online.yudream.base.plugin.bilibilitriple.application.BiliGateway.Session;
import online.yudream.base.plugin.spi.system.secret.PluginSecretStore;

/** Temporary scan credentials have an explicit expiry and live only in encrypted SecretStore. */
public final class SessionVault {
    public record Pending(String ticket, String qrKey, String url, String cookie, long expiresAt,
                          long nextPollAt, Session candidate, long candidateUntil) { }
    private final PluginSecretStore secrets;
    private final ObjectMapper mapper;
    public SessionVault(PluginSecretStore secrets, ObjectMapper mapper) { this.secrets = secrets; this.mapper = mapper; }
    public Optional<Pending> find(String userId) {
        return secrets.get(key(userId)).map(bytes -> {
            try { return mapper.readValue(bytes, Pending.class); }
            catch (java.io.IOException e) { throw new IllegalStateException("临时会话无法读取，请重新扫码"); }
        });
    }
    public void save(String userId, Pending pending) {
        try { secrets.put(key(userId), mapper.writeValueAsBytes(pending)); }
        catch (java.io.IOException e) { throw new IllegalStateException("无法保存临时会话"); }
    }
    public void delete(String userId) { secrets.delete(key(userId)); }
    private String key(String userId) { return "pending-" + userId; }
}
