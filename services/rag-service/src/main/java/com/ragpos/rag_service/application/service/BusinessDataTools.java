package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.BusinessDataPort;
import com.ragpos.rag_service.application.port.out.BusinessDataPort.Caller;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The sales-data tools the assistant can call: each reads one service with the caller's credentials and writes the
 * result as short Vietnamese text the chat model answers from. A failure (no permission, service down) becomes a source
 * saying so, so the answer can tell the user why the figures are missing instead of guessing them.
 */
@Component
public class BusinessDataTools {

    public static final List<String> TOOLS = List.of("revenue", "top_products", "orders", "product_stock", "staff", "catalog");

    static final int MAX_RANGE_DAYS = 366;
    private static final int ORDER_PAGE = 100;
    private static final int ORDER_PAGES = 10;
    private static final int RECENT = 5;
    private static final int LEDGER_SIZE = 50;
    private static final int LEDGER_SHOWN = 10;
    private static final int DEFAULT_LEDGER_DAYS = 30;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    private static final Map<String, String> ORDER_STATUS = Map.of(
            "DRAFT", "Nháp", "AWAITING_PAYMENT", "Chờ thanh toán", "PAID_PENDING_STOCK", "Đã thu, chờ trừ kho",
            "COMPLETED", "Hoàn tất", "CANCELLED", "Đã hủy", "RETURN_PROCESSING", "Đang xử lý trả hàng",
            "PARTIALLY_RETURNED", "Trả một phần", "RETURNED", "Đã trả hàng");
    private static final Map<String, String> MOVEMENT = Map.of(
            "STOCK_IN", "Nhập kho", "STOCK_OUT", "Xuất kho", "SALE_OUT", "Xuất bán", "RETURN_IN", "Nhận trả hàng",
            "ADJUSTMENT", "Điều chỉnh kiểm kê");

    private final BusinessDataPort data;
    private final StoreDataTools store;
    private final Clock clock;

    public BusinessDataTools(BusinessDataPort data, StoreDataTools store, Clock clock) {
        this.data = data;
        this.store = store;
        this.clock = clock;
    }

    public ContextSource run(String tool, JsonNode args, Caller caller) {
        try {
            return switch (tool) {
                case "revenue" -> revenue(args, caller);
                case "top_products" -> topProducts(args, caller);
                case "orders" -> orders(args, caller);
                case "product_stock" -> productStock(args, caller);
                case "staff" -> store.staff(args, caller);
                case "catalog" -> store.catalog(args, caller);
                default -> throw new IllegalArgumentException("Unknown tool " + tool);
            };
        } catch (DomainException e) {
            String title = TITLES.getOrDefault(tool, "Dữ liệu bán hàng");
            String text = "Không lấy được dữ liệu: " + e.getMessage();
            return "staff".equals(tool) || "catalog".equals(tool) ? storeSource(title, text) : source(title, text);
        }
    }

    private static final Map<String, String> TITLES = Map.of(
            "revenue", "Báo cáo doanh thu", "top_products", "Báo cáo sản phẩm", "orders", "Danh sách đơn hàng",
            "product_stock", "Tồn kho và lịch sử nhập xuất", "staff", "Tài khoản nhân sự", "catalog", "Danh mục sản phẩm");

    // ---- tools -----------------------------------------------------------------------------------------------------

    private ContextSource revenue(JsonNode args, Caller caller) {
        LocalDate[] range = range(args, 0);
        JsonNode report = data.revenue(caller, range[0], range[1]);
        JsonNode totals = report.path("totals");
        StringBuilder text = new StringBuilder();
        text.append("Khoảng thời gian: ").append(period(range)).append(" (giờ Việt Nam), đơn vị VND.\n");
        text.append("Tổng tiền bán: ").append(money(totals.path("salesAmount")))
                .append("; tiền hoàn trả: ").append(money(totals.path("refundAmount")))
                .append("; doanh thu thuần (bán trừ hoàn): ").append(money(totals.path("netAmount")))
                .append("; số đơn hoàn tất: ").append(totals.path("completedOrderCount").asLong()).append(".\n");
        JsonNode byMethod = report.path("byMethod");
        if (byMethod.isObject()) {
            text.append("Theo phương thức thanh toán: tiền mặt ").append(money(byMethod.path("cashSalesAmount")))
                    .append(", chuyển khoản ").append(money(byMethod.path("transferSalesAmount")))
                    .append("; hoàn tiền mặt ").append(money(byMethod.path("cashRefundAmount")))
                    .append(", hoàn chuyển khoản ").append(money(byMethod.path("transferRefundAmount"))).append(".\n");
        }
        JsonNode rows = report.path("rows");
        if (rows.size() > 1) {
            text.append("Theo ngày (chỉ những ngày có phát sinh):\n");
            for (JsonNode row : rows) {
                if (row.path("completedOrderCount").asLong() == 0 && signum(row.path("netAmount")) == 0
                        && signum(row.path("refundAmount")) == 0) continue;
                text.append("- ").append(day(row.path("periodStart"))).append(": bán ").append(money(row.path("salesAmount")))
                        .append(", hoàn ").append(money(row.path("refundAmount"))).append(", thuần ").append(money(row.path("netAmount")))
                        .append(", ").append(row.path("completedOrderCount").asLong()).append(" đơn hoàn tất\n");
            }
        }
        appendSync(text, report.path("sync"));
        return source("Doanh thu " + period(range), text.toString());
    }

    private ContextSource topProducts(JsonNode args, Caller caller) {
        LocalDate[] range = range(args, 0);
        String sort = "quantity".equals(args.path("sort").asString("")) ? "quantity" : "revenue";
        JsonNode report = data.products(caller, range[0], range[1], sort);
        StringBuilder text = new StringBuilder("Khoảng thời gian: ").append(period(range)).append(", sắp theo ")
                .append("quantity".equals(sort) ? "số lượng bán thuần" : "doanh thu thuần").append(".\n");
        JsonNode rows = report.path("rows");
        if (rows.isEmpty()) text.append("Không có sản phẩm nào được bán trong khoảng này.\n");
        int shown = 0;
        for (JsonNode row : rows) {
            if (shown++ == 10) break;
            String unit = row.path("unitCode").asString("");
            text.append(shown).append(". ").append(row.path("productName").asString("")).append(" (SKU ").append(row.path("sku").asString(""))
                    .append("): bán ").append(quantity(row.path("soldQuantity"))).append(' ').append(unit)
                    .append(", trả ").append(quantity(row.path("returnedQuantity")))
                    .append(", thuần ").append(quantity(row.path("netQuantity"))).append(' ').append(unit)
                    .append("; doanh thu thuần ").append(money(row.path("netAmount"))).append('\n');
        }
        appendSync(text, report.path("sync"));
        return source("Sản phẩm bán ra " + period(range), text.toString());
    }

    private ContextSource orders(JsonNode args, Caller caller) {
        String status = args.path("status").asString("").toUpperCase(Locale.ROOT);
        if (!ORDER_STATUS.containsKey(status)) status = null;
        boolean ranged = args.hasNonNull("from") || args.hasNonNull("to");
        if (!ranged) {
            JsonNode page = data.orders(caller, null, null, status, 0, RECENT);
            StringBuilder text = new StringBuilder(RECENT + " đơn hàng mới nhất (mới nhất trước")
                    .append(status == null ? "" : ", trạng thái " + ORDER_STATUS.get(status)).append("):\n");
            appendOrders(text, page.path("items"), RECENT);
            if (page.path("items").isEmpty()) text.append("Chưa có đơn hàng nào.\n");
            return source("Đơn hàng mới nhất", text.toString());
        }
        LocalDate[] range = range(args, 0);
        ZoneId zone = clock.getZone();
        Instant from = range[0].atStartOfDay(zone).toInstant();
        Instant to = range[1].plusDays(1).atStartOfDay(zone).toInstant();
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        BigDecimal completedTotal = BigDecimal.ZERO;
        int count = 0;
        boolean more = false;
        JsonNode first = null;
        for (int p = 0; p < ORDER_PAGES; p++) {
            JsonNode page = data.orders(caller, from, to, status, p, ORDER_PAGE);
            if (first == null) first = page;
            for (JsonNode order : page.path("items")) {
                count++;
                String s = order.path("status").asString("");
                byStatus.merge(ORDER_STATUS.getOrDefault(s, s), 1, Integer::sum);
                if ("COMPLETED".equals(s)) completedTotal = completedTotal.add(decimal(order.path("totalAmount")));
            }
            more = page.path("hasNext").asBoolean(false);
            if (!more) break;
        }
        StringBuilder text = new StringBuilder("Đơn hàng tạo trong khoảng ").append(period(range))
                .append(status == null ? "" : ", trạng thái " + ORDER_STATUS.get(status)).append(": ")
                .append(more ? "hơn " : "").append(count).append(" đơn");
        if (!byStatus.isEmpty()) {
            text.append(" (");
            byStatus.forEach((s, n) -> text.append(s).append(": ").append(n).append(", "));
            text.setLength(text.length() - 2);
            text.append(')');
        }
        text.append(". Tổng tiền các đơn hoàn tất trong danh sách: ").append(format(completedTotal)).append(".\n");
        text.append("Lưu ý: tính theo thời điểm tạo đơn và chỉ gồm các đơn tài khoản này được xem.\n");
        if (count > 0) {
            text.append("Các đơn mới nhất trong khoảng này:\n");
            appendOrders(text, first.path("items"), RECENT);
        }
        return source("Đơn hàng " + period(range), text.toString());
    }

    private void appendOrders(StringBuilder text, JsonNode items, int limit) {
        int shown = 0;
        for (JsonNode order : items) {
            if (shown++ == limit) break;
            String s = order.path("status").asString("");
            text.append("- Đơn ").append(order.path("orderNumber").asString("")).append(" tạo lúc ").append(time(order.path("createdAt")))
                    .append(": ").append(ORDER_STATUS.getOrDefault(s, s)).append(", tổng ").append(money(order.path("totalAmount"))).append('\n');
        }
    }

    private ContextSource productStock(JsonNode args, Caller caller) {
        String product = args.path("product").asString("").strip();
        if (product.isEmpty()) {
            return source("Tồn kho", "Câu hỏi chưa nêu tên hoặc mã sản phẩm cần xem.");
        }
        boolean ranged = args.hasNonNull("from") || args.hasNonNull("to");
        LocalDate[] range = range(args, DEFAULT_LEDGER_DAYS);
        ZoneId zone = clock.getZone();
        JsonNode balances = data.balances(caller, product, 0, 5);
        JsonNode items = balances.path("items");
        if (items.isEmpty()) {
            return source("Tồn kho \"" + product + "\"", "Không tìm thấy sản phẩm nào khớp với \"" + product + "\" trong kho.");
        }
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (JsonNode item : items) {
            if (shown++ == 3) break;
            String unit = item.path("unitCode").asString("");
            text.append("Sản phẩm ").append(item.path("productName").asString("")).append(" (SKU ").append(item.path("sku").asString(""))
                    .append("): tồn thực tế ").append(quantity(item.path("onHandQuantity"))).append(' ').append(unit)
                    .append(", đang giữ cho đơn ").append(quantity(item.path("reservedQuantity")))
                    .append(", có thể bán ").append(quantity(item.path("availableQuantity"))).append(' ').append(unit);
            if (!item.path("minimumQuantity").isNull() && !item.path("minimumQuantity").isMissingNode()) {
                text.append(", mức tối thiểu ").append(quantity(item.path("minimumQuantity")));
            }
            text.append(".\n");
            text.append(ledger(caller, item, range, zone, ranged));
        }
        if (items.size() > 3) text.append("Còn ").append(items.size() - 3).append(" sản phẩm khác khớp tên; hãy nêu rõ mã SKU nếu cần.\n");
        return source("Tồn kho và nhập xuất \"" + product + "\" " + period(range), text.toString());
    }

    private String ledger(Caller caller, JsonNode item, LocalDate[] range, ZoneId zone, boolean ranged) {
        StringBuilder text = new StringBuilder();
        UUID productId;
        try {
            productId = UUID.fromString(item.path("productId").asString(""));
        } catch (IllegalArgumentException e) {
            return "";
        }
        String unit = item.path("unitCode").asString("");
        JsonNode ledger;
        try {
            ledger = data.ledger(caller, productId, range[0].atStartOfDay(zone).toInstant(),
                    range[1].plusDays(1).atStartOfDay(zone).toInstant(), LEDGER_SIZE);
        } catch (DomainException e) {
            return "Không lấy được lịch sử nhập xuất kho: " + e.getMessage() + "\n";
        }
        JsonNode entries = ledger.path("items");
        text.append("Lịch sử nhập xuất ").append(period(range)).append(ranged ? "" : " (mặc định 30 ngày gần nhất)").append(": ");
        if (entries.isEmpty()) return text.append("không có biến động.\n").toString();
        BigDecimal in = BigDecimal.ZERO;
        BigDecimal out = BigDecimal.ZERO;
        Map<String, BigDecimal> byType = new LinkedHashMap<>();
        for (JsonNode entry : entries) {
            BigDecimal delta = decimal(entry.path("deltaQuantity"));
            if (delta.signum() > 0) in = in.add(delta);
            else out = out.add(delta.negate());
            String type = entry.path("movementType").asString("");
            byType.merge(MOVEMENT.getOrDefault(type, type), delta, BigDecimal::add);
        }
        long total = ledger.path("totalElements").asLong(entries.size());
        text.append("tổng nhập ").append(plain(in)).append(' ').append(unit).append(", tổng xuất ").append(plain(out)).append(' ').append(unit);
        text.append(" (");
        byType.forEach((type, delta) -> text.append(type).append(' ').append(signed(delta)).append(", "));
        text.setLength(text.length() - 2);
        text.append(')');
        if (total > entries.size()) text.append("; chỉ tính ").append(entries.size()).append(" giao dịch gần nhất trên tổng ").append(total);
        text.append(".\nCác giao dịch gần nhất:\n");
        int shown = 0;
        for (JsonNode entry : entries) {
            if (shown++ == LEDGER_SHOWN) break;
            String type = entry.path("movementType").asString("");
            text.append("- ").append(time(entry.path("createdAt"))).append(": ").append(MOVEMENT.getOrDefault(type, type)).append(' ')
                    .append(signed(decimal(entry.path("deltaQuantity")))).append(' ').append(unit)
                    .append(", tồn sau ").append(quantity(entry.path("afterOnHand")));
            String voucher = entry.path("voucherCode").asString("");
            if (!voucher.isBlank()) text.append(", phiếu ").append(voucher);
            String note = entry.path("note").asString("");
            if (!note.isBlank()) text.append(", ghi chú: ").append(note);
            text.append('\n');
        }
        return text.toString();
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** [from, to] from args (yyyy-MM-dd, inclusive); a missing end is today, a missing start is {@code defaultDays} before the end. */
    LocalDate[] range(JsonNode args, int defaultDays) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = date(args.path("from"));
        LocalDate to = date(args.path("to"));
        if (to == null) to = from != null && defaultDays == 0 ? from : today;
        if (from == null) from = to.minusDays(defaultDays);
        if (from.isAfter(to)) {
            LocalDate swap = from;
            from = to;
            to = swap;
        }
        if (from.plusDays(MAX_RANGE_DAYS).isBefore(to)) from = to.minusDays(MAX_RANGE_DAYS);
        return new LocalDate[]{from, to};
    }

    private static LocalDate date(JsonNode node) {
        String text = node.asString("").strip();
        if (text.isEmpty()) return null;
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String period(LocalDate[] range) {
        return range[0].equals(range[1]) ? "ngày " + DATE.format(range[0]) : "từ " + DATE.format(range[0]) + " đến " + DATE.format(range[1]);
    }

    private static String day(JsonNode node) {
        LocalDate date = date(node);
        return date == null ? node.asString("") : DATE.format(date);
    }

    private String time(JsonNode node) {
        try {
            return TIME.format(Instant.parse(node.asString("")).atZone(clock.getZone()));
        } catch (DateTimeParseException e) {
            return node.asString("");
        }
    }

    private void appendSync(StringBuilder text, JsonNode sync) {
        if (sync.hasNonNull("lastDataAppliedAt")) {
            text.append("Số liệu báo cáo được cập nhật lần cuối lúc ").append(time(sync.path("lastDataAppliedAt")))
                    .append("; đơn vừa hoàn tất có thể chưa được tính.\n");
        }
    }

    static BigDecimal decimal(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return BigDecimal.ZERO;
        if (node.isNumber()) return node.decimalValue();
        try {
            return new BigDecimal(node.asString("0"));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static int signum(JsonNode node) {
        return decimal(node).signum();
    }

    static String money(JsonNode node) {
        return format(decimal(node));
    }

    static String format(BigDecimal amount) {
        NumberFormat format = NumberFormat.getNumberInstance(Locale.of("vi", "VN"));
        format.setMaximumFractionDigits(0);
        return format.format(amount) + " đ";
    }

    private static String quantity(JsonNode node) {
        return plain(decimal(node));
    }

    static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String signed(BigDecimal value) {
        return (value.signum() > 0 ? "+" : "") + plain(value);
    }

    private static ContextSource source(String title, String text) {
        return new ContextSource(ContextSource.DATA, "Dữ liệu bán hàng – " + title, text.strip(),
                Map.of("kind", ContextSource.DATA, "title", title));
    }

    /** Staff and product catalogue: data of the store, not sales figures. */
    static ContextSource storeSource(String title, String text) {
        return new ContextSource(ContextSource.DATA, "Dữ liệu cửa hàng – " + title, text.strip(),
                Map.of("kind", ContextSource.DATA, "title", title));
    }
}
