package com.ragpos.order_service.adapter.out.persistence;

import java.math.BigDecimal;
import java.util.UUID;

import com.ragpos.order_service.application.command.EditDraftOrder;
import com.ragpos.order_service.application.command.EditDraftOrder.Conflict;
import com.ragpos.order_service.application.command.EditDraftOrder.NotFound;
import com.ragpos.order_service.application.command.EditDraftOrder.Product;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class DraftOrderLinesPersistence implements EditDraftOrder.Store {

    private final JdbcClient jdbc;

    DraftOrderLinesPersistence(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void add(UUID tenantId, UUID actorId, UUID orderId, UUID productId, Product product, BigDecimal quantity) {
        String currency = lockDraft(tenantId, actorId, orderId);
        if (!currency.equals(product.currency())) {
            throw new Conflict("Product and order currencies differ");
        }
        BigDecimal gross = EditDraftOrder.grossAmount(productId, quantity, product.price(), product.quantityScale());
        int inserted = itemSql("""
                INSERT INTO order_items (order_item_id, tenant_id, order_id, product_id, sku_snapshot,
                    product_name_snapshot, unit_snapshot, quantity_scale_snapshot, quantity, unit_price,
                    gross_line_amount, line_discount_amount)
                VALUES (:itemId, :tenant, :order, :product, :sku, :name, :unit, :scale, :quantity, :price, :gross, 0)
                ON CONFLICT (tenant_id, order_id, product_id) DO NOTHING
                """, tenantId, orderId, productId)
                .param("itemId", UUID.randomUUID()).param("sku", product.sku()).param("name", product.name())
                .param("unit", product.unit()).param("scale", product.quantityScale()).param("quantity", quantity)
                .param("price", product.price()).param("gross", gross).update();
        if (inserted == 0) {
            throw new Conflict("Product already exists on the order");
        }
        saveChange(tenantId, actorId, orderId, productId, "ADD_ITEM");
    }

    @Override
    @Transactional
    public void changeQuantity(UUID tenantId, UUID actorId, UUID orderId, UUID productId, BigDecimal quantity) {
        lockDraft(tenantId, actorId, orderId);
        Item item = itemSql("""
                SELECT quantity, unit_price, quantity_scale_snapshot, line_discount_amount FROM order_items
                WHERE tenant_id = :tenant AND order_id = :order AND product_id = :product
                """, tenantId, orderId, productId)
                .query((row, index) -> new Item(row.getBigDecimal("quantity"), row.getBigDecimal("unit_price"),
                        row.getInt("quantity_scale_snapshot"), row.getBigDecimal("line_discount_amount")))
                .optional().orElseThrow(() -> new NotFound("Order item not found"));
        BigDecimal gross = EditDraftOrder.grossAmount(productId, quantity, item.price(), item.quantityScale());
        if (gross.compareTo(item.discount()) < 0) {
            throw new Conflict("Line amount cannot be lower than the saved discount");
        }
        if (quantity.compareTo(item.quantity()) == 0) {
            return;
        }
        itemSql("""
                UPDATE order_items SET quantity = :quantity, gross_line_amount = :gross, updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order AND product_id = :product
                """, tenantId, orderId, productId).param("quantity", quantity).param("gross", gross).update();
        saveChange(tenantId, actorId, orderId, productId, "CHANGE_ITEM_QUANTITY");
    }

    @Override
    @Transactional
    public void remove(UUID tenantId, UUID actorId, UUID orderId, UUID productId) {
        lockDraft(tenantId, actorId, orderId);
        int deleted = itemSql("""
                DELETE FROM order_items WHERE tenant_id = :tenant AND order_id = :order AND product_id = :product
                """, tenantId, orderId, productId).update();
        if (deleted == 0) {
            throw new NotFound("Order item not found");
        }
        saveChange(tenantId, actorId, orderId, productId, "REMOVE_ITEM");
    }

    private String lockDraft(UUID tenantId, UUID actorId, UUID orderId) {
        String currency = jdbc.sql("""
                SELECT status, currency FROM orders
                WHERE tenant_id = :tenant AND order_id = :order AND created_by = :actor
                FOR UPDATE
                """)
                .param("tenant", tenantId).param("order", orderId).param("actor", actorId)
                .query((row, index) -> {
                    if (!"DRAFT".equals(row.getString("status"))) {
                        throw new Conflict("Only a draft order can be edited");
                    }
                    return row.getString("currency");
                }).optional().orElseThrow(() -> new NotFound("Order not found"));
        boolean reserving = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM operation_requests
                    WHERE tenant_id = :tenant AND operation_type = 'RESERVE_ORDER'
                      AND request_key = :key AND status = 'PROCESSING')
                """).param("tenant", tenantId).param("key", orderId.toString()).query(Boolean.class).single();
        if (reserving) {
            throw new Conflict("Order reservation needs reconciliation");
        }
        return currency;
    }

    private void saveChange(UUID tenantId, UUID actorId, UUID orderId, UUID productId, String action) {
        BigDecimal updatedGross = jdbc.sql("""
                SELECT COALESCE(SUM(gross_line_amount), 0) FROM order_items
                WHERE tenant_id = :tenant AND order_id = :order
                """)
                .param("tenant", tenantId).param("order", orderId).query(BigDecimal.class).single();
        if (updatedGross.precision() > 18) {
            throw new EditDraftOrder.InvalidItem("Order amount exceeds the supported range");
        }
        jdbc.sql("""
                UPDATE orders SET gross_amount = :gross, discount_amount = (
                    SELECT COALESCE(SUM(line_discount_amount), 0) FROM order_items
                    WHERE tenant_id = :tenant AND order_id = :order
                ), updated_at = CURRENT_TIMESTAMP
                WHERE tenant_id = :tenant AND order_id = :order
                """).param("gross", updatedGross).param("tenant", tenantId).param("order", orderId).update();
        itemSql("""
                INSERT INTO order_history (history_id, tenant_id, order_id, action, old_status, new_status,
                    actor_user_id, details, occurred_at)
                VALUES (:history, :tenant, :order, :action, 'DRAFT', 'DRAFT', :actor,
                    jsonb_build_object('product_id', CAST(:product AS uuid)), CURRENT_TIMESTAMP)
                """, tenantId, orderId, productId)
                .param("history", UUID.randomUUID()).param("action", action).param("actor", actorId).update();
    }

    private JdbcClient.StatementSpec itemSql(String sql, UUID tenantId, UUID orderId, UUID productId) {
        return jdbc.sql(sql).param("tenant", tenantId).param("order", orderId).param("product", productId);
    }

    private record Item(BigDecimal quantity, BigDecimal price, int quantityScale, BigDecimal discount) {
    }
}
