package com.ragpos.rag_service;

import com.ragpos.common.web.DomainException;
import com.ragpos.rag_service.application.port.out.BusinessDataPort;
import com.ragpos.rag_service.configuration.RagConfig;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The household's services replaced by canned JSON shaped like report-, order-, inventory-, product- and
 * authentication-service answer, and a clock fixed
 * at 22/12/2026 10:00 in Vietnam. Every call is recorded with the credentials it carried.
 */
@TestConfiguration
public class StubBusinessDataConfig {

    public static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 22, 10, 0, 0, 0, RagConfig.STORE_ZONE);
    public static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    public static final UUID MILK = UUID.fromString("22222222-2222-2222-2222-222222222222");
    public static final UUID CANDY = UUID.fromString("33333333-3333-3333-3333-333333333333");
    public static final UUID LAN = UUID.fromString("44444444-4444-4444-4444-444444444444");

    public static class StubBusinessData implements BusinessDataPort {
        private final ObjectMapper json = new ObjectMapper();
        public final List<String> calls = new ArrayList<>();
        public final List<Caller> callers = new ArrayList<>();
        public boolean forbidReports;

        public void reset() {
            calls.clear();
            callers.clear();
            forbidReports = false;
        }

        private void record(String call, Caller caller) {
            calls.add(call);
            callers.add(caller);
        }

        @Override
        public JsonNode revenue(Caller caller, LocalDate from, LocalDate to) {
            record("revenue " + from + " " + to, caller);
            if (forbidReports) throw DomainException.forbidden("BUSINESS_DATA_FORBIDDEN", "Tài khoản không có quyền xem dữ liệu này.");
            return json.readTree("""
                    {"from":"%s","to":"%s","groupBy":"day","timeZone":"Asia/Ho_Chi_Minh","currency":"VND",
                     "sync":{"dataVersion":7,"lastDataAppliedAt":"2026-12-22T02:55:00Z","syncStatus":"OK"},
                     "totals":{"salesAmount":1250000,"refundAmount":50000,"netAmount":1200000,"completedOrderCount":8},
                     "rows":[{"period":"2026-12-21","periodStart":"2026-12-21","periodEnd":"2026-12-21","label":"21/12",
                              "salesAmount":1250000,"refundAmount":50000,"netAmount":1200000,"completedOrderCount":8}],
                     "byMethod":{"cashSalesAmount":750000,"transferSalesAmount":500000,"cashRefundAmount":50000,"transferRefundAmount":0}}
                    """.formatted(from, to));
        }

        @Override
        public JsonNode products(Caller caller, LocalDate from, LocalDate to, String sort) {
            record("products " + from + " " + to + " " + sort, caller);
            return json.readTree("""
                    {"rows":[{"productId":"%s","sku":"CF-001","productName":"Cà phê sữa","unitCode":"ly","soldQuantity":40,
                              "returnedQuantity":1,"netQuantity":39,"salesAmount":800000,"refundAmount":20000,"netAmount":780000}]}
                    """.formatted(PRODUCT));
        }

        @Override
        public JsonNode orders(Caller caller, Instant createdFrom, Instant createdTo, String status, int page, int size) {
            record("orders " + createdFrom + " " + createdTo + " " + status + " " + page + " " + size, caller);
            return json.readTree("""
                    {"items":[
                      {"orderId":"%s","orderNumber":"HD-0042","createdAt":"2026-12-22T02:30:00Z","status":"COMPLETED","totalAmount":150000,"currency":"VND"},
                      {"orderId":"%s","orderNumber":"HD-0041","createdAt":"2026-12-22T01:10:00Z","status":"CANCELLED","totalAmount":90000,"currency":"VND"},
                      {"orderId":"%s","orderNumber":"HD-0040","createdAt":"2026-12-22T00:05:00Z","status":"COMPLETED","totalAmount":60000,"currency":"VND"}],
                     "page":%d,"size":%d,"hasNext":false}
                    """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), page, size));
        }

        @Override
        public JsonNode balances(Caller caller, String query, int page, int size) {
            record("balances " + query, caller);
            String q = query == null ? "" : query.toLowerCase();
            List<String> items = new ArrayList<>();
            if (q.isEmpty() || q.contains("abc")) items.add("""
                    {"productId":"%s","sku":"ABC-1","productName":"Bánh ABC","unitCode":"gói","onHandQuantity":120,
                     "reservedQuantity":5,"availableQuantity":115,"minimumQuantity":20,"stockStatus":"NORMAL","isUnderThreshold":false}
                    """.formatted(PRODUCT));
            if (q.isEmpty()) {
                items.add("""
                        {"productId":"%s","sku":"SUA-1","productName":"Sữa tươi 1L","unitCode":"hộp","onHandQuantity":3,
                         "reservedQuantity":0,"availableQuantity":3,"minimumQuantity":10,"stockStatus":"LOW_STOCK","isUnderThreshold":true}
                        """.formatted(MILK));
                items.add("""
                        {"productId":"%s","sku":"KEO-1","productName":"Kẹo bạc hà","unitCode":"gói","onHandQuantity":0,
                         "reservedQuantity":0,"availableQuantity":0,"minimumQuantity":5,"stockStatus":"OUT_OF_STOCK","isUnderThreshold":true}
                        """.formatted(CANDY));
            }
            return json.readTree("{\"items\":[" + String.join(",", items) + "],\"page\":" + page + ",\"totalElements\":"
                    + items.size() + ",\"totalPages\":1}");
        }

        @Override
        public JsonNode catalog(Caller caller, String query, int page, int size) {
            record("catalog " + query, caller);
            String q = query == null ? "" : query.toLowerCase();
            List<String> items = new ArrayList<>();
            if (q.isEmpty() || q.contains("abc")) items.add("""
                    {"productId":"%s","sku":"ABC-1","barcode":"8930001","productName":"Bánh ABC","categoryName":"Bánh kẹo",
                     "unitCode":"gói","sellingPrice":15000,"currency":"VND","status":"ACTIVE"}""".formatted(PRODUCT));
            if (q.isEmpty() || q.contains("sữa")) items.add("""
                    {"productId":"%s","sku":"SUA-1","productName":"Sữa tươi 1L","categoryName":"Sữa",
                     "unitCode":"hộp","sellingPrice":32000,"currency":"VND","status":"ACTIVE"}""".formatted(MILK));
            if (q.isEmpty()) items.add("""
                    {"productId":"%s","sku":"KEO-1","productName":"Kẹo bạc hà","categoryName":"Bánh kẹo",
                     "unitCode":"gói","sellingPrice":5000,"currency":"VND","status":"DISCONTINUED"}""".formatted(CANDY));
            return json.readTree("{\"items\":[" + String.join(",", items) + "],\"page\":" + page + ",\"size\":" + size
                    + ",\"totalElements\":" + items.size() + ",\"totalPages\":1}");
        }

        @Override
        public JsonNode staff(Caller caller) {
            record("staff", caller);
            return json.readTree("""
                    [{"userId":"%s","fullName":"Chủ Hoa","email":"owner@example.com","roleCode":"OWNER","status":"ACTIVE","lastLoginAt":"2026-12-22T01:00:00Z"},
                     {"userId":"%s","fullName":"Trần Minh","email":"minh@example.com","phone":"0901000001","roleCode":"MANAGER","status":"ACTIVE","lastLoginAt":"2026-12-21T02:00:00Z"},
                     {"userId":"%s","fullName":"Lê Lan","email":"lan@example.com","roleCode":"SALES_STAFF","status":"ACTIVE","lastLoginAt":null},
                     {"userId":"%s","fullName":"Phạm Bình","email":"binh@example.com","roleCode":"SALES_STAFF","status":"LOCKED","lastLoginAt":null},
                     {"userId":"%s","fullName":"Võ Kho","email":"kho@example.com","roleCode":"WAREHOUSE_STAFF","status":"ACTIVE","lastLoginAt":null}]
                    """.formatted(UUID.randomUUID(), UUID.randomUUID(), LAN, UUID.randomUUID(), UUID.randomUUID()));
        }

        @Override
        public JsonNode staffPermissions(Caller caller, UUID userId) {
            record("permissions " + (LAN.equals(userId) ? "LAN" : "other"), caller);
            if (LAN.equals(userId)) return json.readTree("""
                    {"userId":"%s","roleCode":"SALES_STAFF","rolePermissions":["sales.order.create","sales.order.read.own","law.access"],
                     "overrides":[{"permissionCode":"inventory.read","effect":"ALLOW"},{"permissionCode":"law.access","effect":"DENY"}],
                     "effectivePermissions":["sales.order.create","sales.order.read.own","inventory.read"]}
                    """.formatted(userId));
            return json.readTree("{\"userId\":\"%s\",\"overrides\":[],\"effectivePermissions\":[\"product.read\"]}".formatted(userId));
        }

        @Override
        public JsonNode ledger(Caller caller, UUID productId, Instant from, Instant to, int size) {
            record("ledger " + productId + " " + from + " " + to, caller);
            return json.readTree("""
                    {"items":[
                      {"movementType":"SALE_OUT","deltaQuantity":-10,"afterOnHand":120,"createdAt":"2026-12-21T09:00:00Z"},
                      {"movementType":"STOCK_IN","deltaQuantity":100,"afterOnHand":130,"voucherCode":"PN-007","note":"Nhập từ NCC Minh Phát","createdAt":"2026-12-20T03:00:00Z"}],
                     "totalElements":2}
                    """);
        }
    }

    @Bean
    @Primary
    public StubBusinessData stubBusinessData() {
        return new StubBusinessData();
    }

    @Bean
    @Primary
    public Clock fixedStoreClock() {
        return Clock.fixed(NOW.toInstant(), RagConfig.STORE_ZONE);
    }
}
