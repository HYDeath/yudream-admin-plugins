package online.yudream.base.plugin.mcguild.application.service;

import java.util.Optional;
import online.yudream.base.plugin.mcguild.domain.aggregate.Guild;
import online.yudream.base.plugin.mcguild.domain.repo.GuildRepository;
import online.yudream.base.plugin.mcguild.domain.service.GuildPermissions;
import online.yudream.base.plugin.mcguild.domain.valobj.GuildSettings;
import online.yudream.base.plugin.mcguild.domain.valobj.LogoRules;
import online.yudream.base.plugin.mcguild.infrastructure.image.LogoNormalizer;
import online.yudream.base.plugin.mcguild.infrastructure.storage.GuildLogoStore;
import online.yudream.base.plugin.spi.system.storage.PluginStoredFile;

/**
 * 公会 LOGO 的自助上传与读取。
 *
 * <p>授权链：登录态 userId → 已审核绑定 UUID → 在该公会的语义角色 → 配置允许上传 → 才处理字节。
 * 顺序刻意把「授权」放在「解码/压缩」之前，未授权请求不消耗图像处理资源。</p>
 */
public class GuildLogoService {

    private final GuildRepository repository;
    private final GuildSettingsService settingsService;
    private final GuildBindingService bindings;
    private final GuildLogoStore store;

    public GuildLogoService(GuildRepository repository, GuildSettingsService settingsService,
                            GuildBindingService bindings, GuildLogoStore store) {
        this.repository = repository;
        this.settingsService = settingsService;
        this.bindings = bindings;
        this.store = store;
    }

    public record LogoResult(String objectKey, int width, int height, int bytes, long updatedAt) {
    }

    public record LogoFile(String contentType, byte[] data, String etag) {
    }

    /** 自助上传：只允许「本公会成员 + 已审核绑定」。 */
    public LogoResult uploadForMe(String userId, String guildId, byte[] data, String declaredType) {
        String uuid = bindings.approvedUuid(userId);
        if (uuid.isEmpty()) {
            throw new LogoPermissionException("请先绑定并审核通过的 Minecraft UUID，再上传公会 LOGO");
        }
        Guild guild = repository.findGuild(guildId)
                .orElseThrow(() -> new LogoNotFoundException("公会不存在或已被同步删除"));
        GuildSettings settings = settingsService.settings();
        if (!settings.logoUploadEnabled()) {
            throw new LogoPermissionException("管理员未开放公会 LOGO 自助上传");
        }
        if (!GuildPermissions.canEditLogo(guild, uuid, settings)) {
            throw new LogoPermissionException("只有本公会成员可以修改本公会 LOGO");
        }
        return persist(guild, data, settings.logoRules(), declaredType);
    }

    /** 管理端上传：跳过成员关系，保留格式/体积校验。 */
    public LogoResult uploadAsAdmin(String guildId, byte[] data, String declaredType) {
        Guild guild = repository.findGuild(guildId)
                .orElseThrow(() -> new LogoNotFoundException("公会不存在或已被同步删除"));
        GuildSettings settings = settingsService.settings();
        return persist(guild, data, settings.logoRules(), declaredType);
    }

    private LogoResult persist(Guild guild, byte[] data, LogoRules rules, String declaredType) {
        LogoNormalizer.NormalizedLogo normalized;
        try {
            normalized = LogoNormalizer.normalize(data, rules);
        } catch (LogoNormalizer.LogoRejectedException e) {
            throw new IllegalStateException(e.getMessage());
        }
        String key = store.put(guild.guildId(), normalized.data(), normalized.contentType());
        // 只回写 LOGO 键，不动快照其它字段（避免与同步任务互相覆盖）。
        repository.saveGuild(guild.withLogoKey(key.isEmpty() ? GuildLogoStore.keyOf(guild.guildId()) : key));
        return new LogoResult(guild.withLogoKey(key).logoKey(), normalized.width(), normalized.height(),
                normalized.data().length, System.currentTimeMillis());
    }

    public Optional<LogoFile> read(String guildId) {
        Optional<Guild> guild = repository.findGuild(guildId);
        if (guild.isEmpty() || !guild.get().hasLogo()) {
            return Optional.empty();
        }
        Optional<PluginStoredFile> file = store.get(guildId);
        if (file.isEmpty()) {
            return Optional.empty();
        }
        PluginStoredFile stored = file.get();
        try (var input = stored.inputStream()) {
            byte[] data = input == null ? new byte[0] : input.readAllBytes();
            if (data.length == 0) {
                return Optional.empty();
            }
            String contentType = stored.contentType() == null || stored.contentType().isBlank()
                    ? LogoRules.PNG : stored.contentType();
            return Optional.of(new LogoFile(contentType, data, GuildLogoStore.etag(data)));
        } catch (java.io.IOException e) {
            return Optional.empty();
        }
    }

    public void removeAsAdmin(String guildId) {
        Guild guild = repository.findGuild(guildId)
                .orElseThrow(() -> new LogoNotFoundException("公会不存在或已被同步删除"));
        store.delete(guildId);
        repository.saveGuild(guild.withLogoKey(""));
    }

    /** 授权失败（未绑定/不是成员/未开放）：控制器转 403。 */
    public static class LogoPermissionException extends RuntimeException {
        public LogoPermissionException(String message) {
            super(message);
        }
    }

    /** 公会不存在：控制器转 404。 */
    public static class LogoNotFoundException extends RuntimeException {
        public LogoNotFoundException(String message) {
            super(message);
        }
    }
}
