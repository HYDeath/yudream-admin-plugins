package online.yudream.plugin.marriagelookup.application;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import online.yudream.plugin.marriagelookup.domain.MarriageException;
import online.yudream.plugin.marriagelookup.domain.MarriageView;
import online.yudream.plugin.marriagelookup.infrastructure.MarriageRepository;

/**
 * Read-only query surface over the mirrored YG-Marriage snapshot.
 *
 * <p>Every ordering is applied here, not by the document store, because the SPI only offers
 * paging. Lists are small (one row per couple), so full traversal is bounded and acceptable.</p>
 */
public final class MarriageService {
    private static final int MAX_ROWS = 5000;

    private final MarriageRepository repository;

    public MarriageService(MarriageRepository repository) {
        this.repository = repository;
    }

    public Map<String, Object> status() {
        Map<String, Object> meta = repository.find(MarriageRepository.META, MarriageRepository.META_ID).orElse(Map.of());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", "snapshot");
        result.put("snapshotAt", score(meta.get("importedAt")));
        result.put("marriages", repository.count(MarriageRepository.MARRIAGES));
        result.put("gifts", repository.count(MarriageRepository.GIFTS));
        result.put("divorces", repository.count(MarriageRepository.DIVORCES));
        return result;
    }

    public List<Map<String, Object>> list(String state, int limit) {
        String wanted = state == null || state.isBlank() ? "MARRIED" : state.toUpperCase();
        if (!wanted.equals("ALL") && !MarriageView.STATES.contains(wanted)) {
            throw new MarriageException(400, "INVALID_STATE", "婚契状态不正确");
        }
        List<Map<String, Object>> rows = marriages();
        if (wanted.equals("ALL")) {
            rows.sort(Comparator.comparingLong((Map<String, Object> row) -> id(row)).reversed());
        } else {
            String target = wanted;
            rows.removeIf(row -> !target.equals(MarriageView.row(row).get("state")));
            rows.sort(Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("married_at"))).reversed()
                    .thenComparing(Comparator.comparingLong(MarriageService::id).reversed()));
        }
        return project(rows, limit);
    }

    public List<Map<String, Object>> rank(String type, int limit) {
        String mode = type == null || type.isBlank() ? "bond" : type;
        List<Map<String, Object>> rows = marriages();
        rows.removeIf(row -> !"MARRIED".equals(MarriageView.row(row).get("state")));
        rows.sort(rankOrder(mode));
        return project(rows, limit);
    }

    public Map<String, Object> overview() {
        List<Map<String, Object>> rows = marriages();
        Map<String, Object> data = MarriageView.overview(rows);

        List<Map<String, Object>> byLevel = new ArrayList<>(rows);
        byLevel.removeIf(row -> !"MARRIED".equals(MarriageView.row(row).get("state")));
        byLevel.sort(rankOrder("level"));

        List<Map<String, Object>> latest = new ArrayList<>(rows);
        latest.sort(Comparator.comparingLong(MarriageService::id).reversed());

        data.put("levelTop", project(byLevel, 5));
        data.put("latest", project(latest, 5));
        return data;
    }

    /** Accepts a player name or a raw UUID: the mirror keeps only names, so UUID queries fail honestly. */
    public Map<String, Object> player(String query) {
        String needle = query == null ? "" : query.trim();
        if (needle.isEmpty()) throw new MarriageException(400, "INVALID_QUERY", "请提供玩家名");
        String lower = needle.toLowerCase();

        Optional<Map<String, Object>> match = marriages().stream()
                .filter(row -> String.valueOf(row.get("first_name")).toLowerCase().equals(lower)
                        || String.valueOf(row.get("second_name")).toLowerCase().equals(lower))
                .max(Comparator.comparingLong(MarriageService::id));
        if (match.isEmpty()) throw new MarriageException(404, "NOT_FOUND", "该玩家暂无婚契记录");

        Map<String, Object> row = match.get();
        return details(row);
    }

    public Map<String, Object> detailsById(String id) {
        long parsed = parseId(id);
        Map<String, Object> row = marriages().stream()
                .filter(candidate -> longValue(candidate.get("id")) == parsed)
                .findFirst()
                .orElseThrow(() -> new MarriageException(404, "NOT_FOUND", "未找到该婚契"));
        return details(row);
    }

    public List<Map<String, Object>> gifts(String marriageId) {
        long parsed = parseId(marriageId);
        return repository.all(MarriageRepository.GIFTS).stream()
                .filter(gift -> longValue(gift.get("marriage_id")) == parsed)
                .sorted(Comparator.comparingLong((Map<String, Object> gift) -> longValue(gift.get("created_at"))).reversed())
                .limit(100)
                .map(MarriageView::gift)
                .toList();
    }

    public List<Map<String, Object>> divorces(int limit) {
        List<Map<String, Object>> rows = repository.all(MarriageRepository.DIVORCES);
        rows.sort(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("created_at"))).reversed());
        return rows.stream().limit(limit).map(MarriageView::divorce).toList();
    }

    private Map<String, Object> details(Map<String, Object> row) {
        Map<String, Object> data = new LinkedHashMap<>(MarriageView.row(row));
        data.put("rankings", ranks(row));
        data.put("divorceRecords", divorceRecords(row));
        data.put("gifts", gifts(String.valueOf(data.get("id"))));
        return data;
    }

    private Map<String, Object> ranks(Map<String, Object> row) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!"MARRIED".equals(MarriageView.row(row).get("state"))) {
            for (String key : List.of("level", "days", "together", "total")) result.put(key, null);
            return result;
        }
        long id = id(row);
        for (String type : List.of("level", "days", "together", "total")) {
            List<Map<String, Object>> ranked = new ArrayList<>(marriages());
            ranked.removeIf(candidate -> !"MARRIED".equals(MarriageView.row(candidate).get("state")));
            ranked.sort(rankOrder(type));
            int index = 0;
            Integer position = null;
            for (Map<String, Object> candidate : ranked) {
                index++;
                if (id(candidate) == id) { position = index; break; }
            }
            result.put(type, position);
        }
        return result;
    }

    private List<Map<String, Object>> divorceRecords(Map<String, Object> row) {
        long marriageId = id(row);
        String first = String.valueOf(MarriageView.row(row).get("firstName"));
        String second = String.valueOf(MarriageView.row(row).get("secondName"));
        return repository.all(MarriageRepository.DIVORCES).stream()
                .filter(record -> longValue(record.get("marriage_id")) == marriageId
                        || first.equals(String.valueOf(record.get("first_name")))
                        || second.equals(String.valueOf(record.get("second_name"))))
                .sorted(Comparator.comparingLong((Map<String, Object> record) -> longValue(record.get("created_at"))).reversed())
                .limit(100)
                .map(MarriageView::divorce)
                .toList();
    }

    private Comparator<Map<String, Object>> rankOrder(String type) {
        return switch (type) {
            case "level" -> Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("bond_level"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("bond_value"))).reversed())
                    .thenComparingLong(row -> longValue(row.get("married_at")));
            case "days" -> Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("married_at")))
                    .thenComparing(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("total_bond_value"))).reversed());
            case "together" -> Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("together_seconds"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("total_bond_value"))).reversed());
            case "total" -> Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("total_bond_value"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("bond_value"))).reversed());
            default -> Comparator
                    .comparingLong((Map<String, Object> row) -> longValue(row.get("bond_value"))).reversed()
                    .thenComparing(Comparator.comparingLong((Map<String, Object> row) -> longValue(row.get("total_bond_value"))).reversed());
        };
    }

    private List<Map<String, Object>> marriages() {
        List<Map<String, Object>> rows = repository.all(MarriageRepository.MARRIAGES);
        if (rows.size() > MAX_ROWS) {
            throw new MarriageException(503, "SNAPSHOT_TOO_LARGE", "婚契快照超出单次读取上限，请先分批导入");
        }
        return new ArrayList<>(rows);
    }

    private static List<Map<String, Object>> project(List<Map<String, Object>> rows, int limit) {
        int bounded = Math.max(1, Math.min(100, limit));
        return rows.stream().limit(bounded).map(MarriageView::row).toList();
    }

    private static long parseId(String value) {
        if (value == null || !value.matches("[0-9]{1,18}")) {
            throw new MarriageException(400, "INVALID_ID", "婚契 ID 不正确");
        }
        return Long.parseLong(value);
    }

    private static long id(Map<String, Object> row) {
        return longValue(row.get("id"));
    }

    private static long longValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value == null) return 0;
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException malformed) {
            return 0;
        }
    }

    private static Object score(Object value) {
        long parsed = longValue(value);
        return parsed > 0 ? String.valueOf(parsed) : null;
    }
}
