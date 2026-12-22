package com.ragpos.rag_service.application.service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.BusinessDataPort;
import com.ragpos.rag_service.application.port.out.BusinessDataPort.Caller;
import com.ragpos.rag_service.domain.model.VietnameseText;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The household's staff accounts (authentication-service) and product catalogue with stock (product- and
 * inventory-service), read with the caller's credentials and written as Vietnamese text. Filters and counts are computed
 * here, so the figures the answer states come from code, not from the chat model.
 */
@Component
public class StoreDataTools {

    static final int MAX_PERMISSION_LOOKUPS = 20;
    static final int MAX_PRODUCTS_SHOWN = 30;
    private static final int PAGE = 100;
    private static final int MAX_PAGES = 10;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    static final Map<String, String> ROLES = Map.of(
            "OWNER", "Chủ hộ", "MANAGER", "Quản lý", "SALES_STAFF", "Nhân viên bán hàng", "WAREHOUSE_STAFF", "Nhân viên kho");
    private static final List<String> ROLE_ORDER = List.of("OWNER", "MANAGER", "SALES_STAFF", "WAREHOUSE_STAFF");
    private static final Map<String, String> USER_STATUS = Map.of(
            "ACTIVE", "đang hoạt động", "LOCKED", "đang bị khóa", "DISABLED", "đã ngừng hoạt động");

    private final BusinessDataPort data;
    private final Clock clock;

    public StoreDataTools(BusinessDataPort data, Clock clock) {
        this.data = data;
        this.clock = clock;
    }

    // ---- staff -----------------------------------------------------------------------------------------------------

    /** args: permissions (boolean), role (MANAGER...), name (part of a name, email or phone). */
    ContextSource staff(JsonNode args, Caller caller) {
        String role = args.path("role").asString("");
        String name = VietnameseText.fold(args.path("name").asString("")).strip();
        boolean permissions = args.path("permissions").asBoolean(false);
        List<JsonNode> all = new ArrayList<>();
        data.staff(caller).forEach(all::add);
        all.sort(Comparator.comparingInt((JsonNode u) -> roleRank(u.path("roleCode").asString("")))
                .thenComparing(u -> u.path("fullName").asString("")));

        Map<String, Integer> byRole = new LinkedHashMap<>();
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        int staffCount = 0;
        for (JsonNode user : all) {
            String r = user.path("roleCode").asString("");
            byRole.merge(ROLES.getOrDefault(r, r), 1, Integer::sum);
            if (!"OWNER".equals(r)) {
                staffCount++;
                String s = user.path("status").asString("");
                byStatus.merge(USER_STATUS.getOrDefault(s, s), 1, Integer::sum);
            }
        }
        StringBuilder text = new StringBuilder("Hộ kinh doanh có ").append(all.size()).append(" tài khoản: ");
        byRole.forEach((r, n) -> text.append(r).append(' ').append(n).append(", "));
        text.setLength(text.length() - 2);
        text.append(".\nSố tài khoản nhân sự (không tính chủ hộ, gồm cả quản lý): ").append(staffCount);
        if (!byStatus.isEmpty()) {
            text.append(" (");
            byStatus.forEach((s, n) -> text.append(n).append(' ').append(s).append(", "));
            text.setLength(text.length() - 2);
            text.append(')');
        }
        text.append(".\n");

        List<JsonNode> shown = all.stream()
                .filter(u -> role.isEmpty() || role.equals(u.path("roleCode").asString("")))
                .filter(u -> name.isEmpty() || VietnameseText.fold(u.path("fullName").asString("") + " " + u.path("email").asString("")
                        + " " + u.path("phone").asString("")).contains(name))
                .toList();
        if (!role.isEmpty() || !name.isEmpty()) {
            text.append("Khớp điều kiện").append(role.isEmpty() ? "" : " vai trò " + ROLES.getOrDefault(role, role))
                    .append(name.isEmpty() ? "" : " tên \"" + args.path("name").asString("") + "\"").append(": ").append(shown.size())
                    .append(" tài khoản.\n");
        }
        text.append("Danh sách:\n");
        for (JsonNode user : shown) {
            String r = user.path("roleCode").asString("");
            String s = user.path("status").asString("");
            text.append("- ").append(user.path("fullName").asString("")).append(" (").append(ROLES.getOrDefault(r, r)).append(", ")
                    .append(USER_STATUS.getOrDefault(s, s)).append("): email ").append(user.path("email").asString("—"));
            String phone = user.path("phone").asString("");
            if (!phone.isBlank()) text.append(", SĐT ").append(phone);
            text.append(", đăng nhập gần nhất ").append(user.hasNonNull("lastLoginAt") ? time(user.path("lastLoginAt")) : "chưa đăng nhập");
            if (user.path("pinLocked").asBoolean(false)) text.append(", mã PIN đang bị khóa");
            text.append('\n');
        }
        if (permissions) {
            int looked = 0;
            for (JsonNode user : shown) {
                if (looked++ == MAX_PERMISSION_LOOKUPS) {
                    text.append("(Chỉ liệt kê quyền của ").append(MAX_PERMISSION_LOOKUPS).append(" tài khoản đầu; hãy hỏi theo tên để xem người khác.)\n");
                    break;
                }
                text.append(permissions(caller, user));
            }
        }
        return BusinessDataTools.storeSource(permissions ? "Tài khoản nhân sự và quyền" : "Tài khoản nhân sự", text.toString());
    }

    private String permissions(Caller caller, JsonNode user) {
        String r = user.path("roleCode").asString("");
        StringBuilder text = new StringBuilder("Quyền của ").append(user.path("fullName").asString("")).append(" (")
                .append(ROLES.getOrDefault(r, r)).append("): ");
        JsonNode view;
        try {
            view = data.staffPermissions(caller, UUID.fromString(user.path("userId").asString("")));
        } catch (DomainException | IllegalArgumentException e) {
            return text.append("không lấy được (").append(e.getMessage()).append(").\n").toString();
        }
        JsonNode effective = view.path("effectivePermissions");
        text.append(effective.size()).append(" quyền hiệu lực\n");
        for (JsonNode code : effective) text.append("  • ").append(PermissionNames.describe(code.asString(""))).append('\n');
        List<String> allowed = new ArrayList<>();
        List<String> denied = new ArrayList<>();
        for (JsonNode o : view.path("overrides")) {
            String code = o.path("permissionCode").asString("");
            if ("DENY".equals(o.path("effect").asString(""))) denied.add(code);
            else allowed.add(code);
        }
        if (!allowed.isEmpty()) text.append("  Được cấp thêm ngoài vai trò: ").append(String.join(", ", allowed)).append('\n');
        if (!denied.isEmpty()) text.append("  Bị thu hồi so với vai trò: ").append(String.join(", ", denied)).append('\n');
        return text.toString();
    }

    private static int roleRank(String role) {
        int i = ROLE_ORDER.indexOf(role);
        return i < 0 ? ROLE_ORDER.size() : i;
    }

    // ---- products --------------------------------------------------------------------------------------------------

    private record Product(JsonNode item, JsonNode balance) {

        BigDecimal price() {
            return BusinessDataTools.decimal(item.path("sellingPrice"));
        }

        BigDecimal onHand() {
            return balance == null ? null : BusinessDataTools.decimal(balance.path("onHandQuantity"));
        }

        boolean out() {
            return balance != null && BusinessDataTools.decimal(balance.path("availableQuantity")).signum() <= 0;
        }

        boolean low() {
            if (balance == null) return false;
            String status = balance.path("stockStatus").asString("");
            return balance.path("isUnderThreshold").asBoolean(false) || balance.path("underThreshold").asBoolean(false)
                    || "LOW_STOCK".equals(status) || "OUT_OF_STOCK".equals(status) || "ALL_RESERVED".equals(status) || out();
        }
    }

    /**
     * args: query (name, SKU or barcode), category, minPrice/maxPrice (VND), minStock/maxStock (on hand), stock (OUT or
     * LOW), sort (price_asc, price_desc, stock_asc, stock_desc).
     */
    ContextSource catalog(JsonNode args, Caller caller) {
        String query = args.path("query").asString("").strip();
        String category = VietnameseText.fold(args.path("category").asString("")).strip();
        BigDecimal minPrice = number(args.path("minPrice"));
        BigDecimal maxPrice = number(args.path("maxPrice"));
        BigDecimal minStock = number(args.path("minStock"));
        BigDecimal maxStock = number(args.path("maxStock"));
        String stock = args.path("stock").asString("");
        String sort = args.path("sort").asString("");
        boolean needsStock = minStock != null || maxStock != null || !stock.isEmpty() || sort.startsWith("stock");

        List<JsonNode> items = new ArrayList<>();
        long total = 0;
        boolean truncated = false;
        for (int p = 0; p < MAX_PAGES; p++) {
            JsonNode page = data.catalog(caller, query, p, PAGE);
            page.path("items").forEach(items::add);
            total = page.path("totalElements").asLong(items.size());
            if (p + 1 >= page.path("totalPages").asInt(0)) break;
            if (p + 1 == MAX_PAGES) truncated = true;
        }
        StringBuilder text = new StringBuilder();
        Map<String, JsonNode> balances = new HashMap<>();
        String stockProblem = null;
        try {
            for (int p = 0; p < MAX_PAGES; p++) {
                JsonNode page = data.balances(caller, query, p, PAGE);
                for (JsonNode b : page.path("items")) balances.put(b.path("productId").asString(""), b);
                if (p + 1 >= page.path("totalPages").asInt(0)) break;
            }
        } catch (DomainException e) {
            stockProblem = e.getMessage();
        }

        List<Product> products = new ArrayList<>();
        for (JsonNode item : items) products.add(new Product(item, balances.get(item.path("productId").asString(""))));
        List<String> conditions = new ArrayList<>();
        if (!query.isEmpty()) conditions.add("tên/mã chứa \"" + query + "\"");
        if (!category.isEmpty()) {
            conditions.add("danh mục \"" + args.path("category").asString("") + "\"");
            products.removeIf(p -> !VietnameseText.fold(p.item().path("categoryName").asString("")).contains(category));
        }
        if (minPrice != null) {
            conditions.add("giá bán từ " + BusinessDataTools.format(minPrice));
            products.removeIf(p -> p.price().compareTo(minPrice) < 0);
        }
        if (maxPrice != null) {
            conditions.add("giá bán đến " + BusinessDataTools.format(maxPrice));
            products.removeIf(p -> p.price().compareTo(maxPrice) > 0);
        }
        if (needsStock && stockProblem == null) {
            if (minStock != null) {
                conditions.add("tồn kho từ " + BusinessDataTools.plain(minStock));
                products.removeIf(p -> p.onHand() == null || p.onHand().compareTo(minStock) < 0);
            }
            if (maxStock != null) {
                conditions.add("tồn kho đến " + BusinessDataTools.plain(maxStock));
                products.removeIf(p -> p.onHand() == null || p.onHand().compareTo(maxStock) > 0);
            }
            if ("OUT".equals(stock)) {
                conditions.add("đã hết hàng (không còn hàng có thể bán)");
                products.removeIf(p -> !p.out());
            } else if ("LOW".equals(stock)) {
                conditions.add("sắp hết hoặc dưới mức tồn tối thiểu");
                products.removeIf(p -> !p.low());
            }
        }
        switch (sort) {
            case "price_asc" -> products.sort(Comparator.comparing(Product::price));
            case "price_desc" -> products.sort(Comparator.comparing(Product::price).reversed());
            case "stock_asc" -> products.sort(Comparator.comparing(p -> p.onHand() == null ? BigDecimal.valueOf(Long.MAX_VALUE) : p.onHand()));
            case "stock_desc" -> products.sort(Comparator.comparing((Product p) -> p.onHand() == null ? BigDecimal.valueOf(Long.MIN_VALUE) : p.onHand()).reversed());
            default -> {
            }
        }

        long active = items.stream().filter(i -> "ACTIVE".equals(i.path("status").asString(""))).count();
        text.append(query.isEmpty() ? "Danh mục sản phẩm của cửa hàng: " : "Sản phẩm khớp \"" + query + "\": ").append(total)
                .append(" sản phẩm (").append(active).append(" đang kinh doanh, ").append(items.size() - active).append(" ngừng kinh doanh")
                .append(truncated ? "; chỉ xét " + items.size() + " sản phẩm đầu" : "").append(").\n");
        if (conditions.size() > (query.isEmpty() ? 0 : 1)) {
            text.append("Điều kiện lọc: ").append(String.join("; ", conditions)).append(". Số sản phẩm thỏa điều kiện: ")
                    .append(products.size()).append(".\n");
        }
        if (needsStock && stockProblem != null) {
            text.append("Không lọc được theo tồn kho: ").append(stockProblem).append('\n');
        } else if (stockProblem != null) {
            text.append("(Không xem được tồn kho: ").append(stockProblem).append(")\n");
        }
        if (products.isEmpty()) {
            text.append("Không có sản phẩm nào thỏa điều kiện.\n");
        } else {
            text.append("Danh sách").append(sortNote(sort)).append(":\n");
            int shown = 0;
            for (Product p : products) {
                if (shown++ == MAX_PRODUCTS_SHOWN) {
                    text.append("... và ").append(products.size() - MAX_PRODUCTS_SHOWN).append(" sản phẩm khác.\n");
                    break;
                }
                text.append(line(p));
            }
        }
        return BusinessDataTools.storeSource(query.isEmpty() ? "Danh mục sản phẩm" : "Sản phẩm \"" + query + "\"", text.toString());
    }

    private static String sortNote(String sort) {
        return switch (sort) {
            case "price_asc" -> " (giá tăng dần)";
            case "price_desc" -> " (giá giảm dần)";
            case "stock_asc" -> " (tồn kho tăng dần)";
            case "stock_desc" -> " (tồn kho giảm dần)";
            default -> "";
        };
    }

    private static String line(Product p) {
        JsonNode item = p.item();
        String unit = item.path("unitCode").asString("");
        StringBuilder text = new StringBuilder("- ").append(item.path("productName").asString("")).append(" (SKU ")
                .append(item.path("sku").asString(""));
        String categoryName = item.path("categoryName").asString("");
        if (!categoryName.isBlank()) text.append(", danh mục ").append(categoryName);
        String barcode = item.path("barcode").asString("");
        if (!barcode.isBlank()) text.append(", mã vạch ").append(barcode);
        text.append("): giá bán ").append(BusinessDataTools.format(p.price())).append('/').append(unit);
        if (p.balance() != null) {
            JsonNode b = p.balance();
            text.append("; tồn ").append(BusinessDataTools.plain(p.onHand())).append(' ').append(unit)
                    .append(", có thể bán ").append(BusinessDataTools.plain(BusinessDataTools.decimal(b.path("availableQuantity"))));
            if (b.hasNonNull("minimumQuantity")) {
                text.append(", mức tối thiểu ").append(BusinessDataTools.plain(BusinessDataTools.decimal(b.path("minimumQuantity"))));
            }
            if (p.out()) text.append(" – HẾT HÀNG");
            else if (p.low()) text.append(" – SẮP HẾT");
        }
        if ("DISCONTINUED".equals(item.path("status").asString(""))) text.append("; ngừng kinh doanh");
        return text.append('\n').toString();
    }

    private static BigDecimal number(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        BigDecimal value = BusinessDataTools.decimal(node);
        return value.signum() < 0 ? null : value;
    }

    private String time(JsonNode node) {
        try {
            return TIME.format(Instant.parse(node.asString("")).atZone(clock.getZone()));
        } catch (DateTimeParseException e) {
            return node.asString("");
        }
    }
}
