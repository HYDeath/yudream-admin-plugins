package online.yudream.base.plugin.accountidentity.infrastructure;

import online.yudream.base.plugin.spi.system.storage.PluginDocumentStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class IdentityRepository {
    private static final int SCAN_PAGE_SIZE = 100;

    public static final String LINKS = "identity_links";
    public static final String CLAIMS = "identity_claims";
    private final PluginDocumentStore documents;

    public IdentityRepository(PluginDocumentStore documents) {
        this.documents = documents;
    }

    public Optional<Map<String, Object>> findLink(String id) {
        return documents.findById(LINKS, id);
    }

    /**
     * The SPI field query is paged and some hosts filter after applying that page.
     * Scan links first so a user's list is not silently capped or truncated.
     */
    public List<Map<String, Object>> findLinksByUser(String userId) {
        return allLinks().stream()
                .filter(document -> Objects.equals(document.get("userId"), userId))
                .toList();
    }

    public List<Map<String, Object>> allLinks() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int page = 1; ; page++) {
            List<Map<String, Object>> rows = documents.findAll(LINKS, page, SCAN_PAGE_SIZE);
            if (rows.isEmpty()) break;
            result.addAll(rows);
            if (rows.size() < SCAN_PAGE_SIZE) break;
        }
        return result;
    }

    public List<Map<String, Object>> page(int page, int size) {
        return documents.findAll(LINKS, Math.max(1, page), Math.max(1, Math.min(size, SCAN_PAGE_SIZE)));
    }

    public long count() {
        return documents.count(LINKS);
    }

    public void saveLink(String id, Map<String, Object> document) {
        documents.save(LINKS, id, document);
    }

    public void deleteLink(String id) {
        documents.delete(LINKS, id);
    }

    public Optional<Map<String, Object>> findClaim(String id) {
        return documents.findById(CLAIMS, id);
    }

    public void saveClaim(String id, Map<String, Object> document) {
        documents.save(CLAIMS, id, document);
    }

    /**
     * Reserves a pending claim when the host implements the SPI CAS operation.
     * A false result is deliberately ambiguous; callers re-read before falling
     * back to the service's local synchronized path.
     */
    public boolean reserveClaim(String id, Map<String, Object> document) {
        return documents.updateIfFieldAtMost(CLAIMS, id, "consumed", 0, document);
    }

    public void deleteClaim(String id) {
        documents.delete(CLAIMS, id);
    }
}
