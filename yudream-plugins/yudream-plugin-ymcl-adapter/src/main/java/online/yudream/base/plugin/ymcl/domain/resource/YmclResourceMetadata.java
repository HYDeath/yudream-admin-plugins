package online.yudream.base.plugin.ymcl.domain.resource;

import java.util.List;
import java.util.Set;

/** 来自提供方 API 的可校验文件身份与分类快照。 */
public record YmclResourceMetadata(String provider, String projectId, String versionId, String filename,
        String title, String type, List<String> categories, List<String> gameVersions, List<String> loaders,
        String sha512, String sha1, long size, List<String> sources) {
    public YmclResourceMetadata {
        if (!Set.of("modrinth", "curseforge").contains(provider)
                || projectId == null || !projectId.matches("[a-zA-Z0-9_-]{1,64}")
                || versionId == null || !versionId.matches("[a-zA-Z0-9_-]{1,64}")
                || !Set.of("mod", "modpack", "resourcepack", "shader", "datapack", "world", "other").contains(type)
                || size <= 0 || sources == null || sources.isEmpty()
                || (sha512 == null && sha1 == null)
                || (sha512 != null && !sha512.matches("[a-f0-9]{128}"))
                || (sha1 != null && !sha1.matches("[a-f0-9]{40}"))) throw new IllegalArgumentException("invalid_resource_metadata");
        categories = List.copyOf(categories);
        gameVersions = List.copyOf(gameVersions);
        loaders = List.copyOf(loaders);
        sources = List.copyOf(sources);
    }

    public String categoryPath() { return "resources/" + provider + "/" + type + "/" + projectId + "/" + versionId; }
}
