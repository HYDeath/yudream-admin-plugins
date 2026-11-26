package online.yudream.plugin.qqbotautomation.infrastructure.media;

import java.util.List;
import java.nio.file.Path;

public interface MediaResolver {
    Post resolve(String url);
    Download download(Asset asset, Path target);
    default List<Comment> comments(Post post) { return List.of(); }
    record Download(Path path, String contentType) { }
    record Asset(String url, String contentType, String referer) { }
    record Comment(String author, String text, long likes) {}
    record CommentSource(String platform, String id) {}
    record Post(String title, List<Asset> assets, String note, CommentSource commentSource) {
        public Post(String title, List<Asset> assets, String note) { this(title, assets, note, null); }
        public Post { assets = List.copyOf(assets); }
    }
}
