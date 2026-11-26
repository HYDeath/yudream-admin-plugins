package online.yudream.plugin.gameassistant.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public record PriceHistory(BigDecimal lowest, String currency, String lowestDate, boolean explicitLowest, List<Point> points, List<Sale> sales) {
    public record Point(String date, BigDecimal price, String currency, int discount) {}
    public record Sale(String start, String end, BigDecimal lowest, int discount) {}

    public static PriceHistory parse(JsonNode data) {
        var sorted = new TreeMap<String, Point>();
        for (JsonNode point : data.path("prices")) {
            String date = date(point.path("date").asText(""));
            BigDecimal price = decimal(point.path("price"));
            if (!date.isEmpty() && price != null) sorted.put(date, new Point(date, price, currency(point.path("currency").asText("")), discount(point)));
        }
        List<Point> points = List.copyOf(sorted.values());
        BigDecimal low = decimal(data.path("lowest_info").path("price"));
        boolean explicit = low != null;
        String day = date(data.path("lowest_info").path("date").asText(""));
        String currency = currency(data.path("lowest_info_v2").path("currency").asText(""));
        if (low == null && !points.isEmpty()) {
            Point point = points.stream().min(Comparator.comparing(Point::price)).orElseThrow();
            low = point.price; day = point.date; currency = point.currency;
        } else if (currency.isEmpty() && !points.isEmpty()) currency = points.getFirst().currency;
        var sales = new ArrayList<Sale>();
        Sale active = null;
        for (Point point : points) {
            if (point.discount > 0) {
                active = active == null ? new Sale(point.date, "", point.price, point.discount)
                        : new Sale(active.start, "", active.lowest.min(point.price), Math.max(active.discount, point.discount));
            } else if (active != null) {
                sales.add(new Sale(active.start, point.date, active.lowest, active.discount)); active = null;
            }
        }
        if (active != null) sales.add(active);
        return new PriceHistory(low, currency, day, explicit, points, List.copyOf(sales));
    }

    public static BigDecimal decimal(JsonNode node) {
        if (node.isMissingNode() || node.isNull() || node.isBoolean()) return null;
        try { BigDecimal value = new BigDecimal(node.asText()); return value.signum() < 0 || value.precision() > 20 || Math.abs(value.scale()) > 6 ? null : value; }
        catch (NumberFormatException error) { return null; }
    }
    private static int discount(JsonNode point) { return Math.max(0, Math.min(100, point.path("discount").asInt(0))); }
    public static String currency(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) { case "RMB", "¥", "CN¥", "人民币" -> "CNY"; case "$", "US$" -> "USD"; default -> value.toUpperCase(Locale.ROOT); };
    }
    private static String date(String value) {
        try {
            if (value.matches("[0-9]{9,13}(?:\\.[0-9]+)?")) {
                long timestamp = new BigDecimal(value).longValue();
                return Instant.ofEpochMilli(timestamp < 100_000_000_000L ? timestamp * 1000 : timestamp).atOffset(ZoneOffset.UTC).toLocalDate().toString();
            }
            return LocalDate.parse(value).toString();
        } catch (DateTimeException | NumberFormatException error) { return ""; }
    }
}
