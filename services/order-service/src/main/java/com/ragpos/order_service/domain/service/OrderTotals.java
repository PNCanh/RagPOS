package com.ragpos.order_service.domain.service;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderEntity;
import com.ragpos.order_service.adapter.out.persistence.entity.OrderItemEntity;

import java.math.BigDecimal;
import java.util.List;

/**
 * Server-side totals (BR-POS05): gross = sum of line gross; the order discount is prorated to lines by
 * gross weight with the rounding remainder on the last line, so sum(line_total) == total_amount.
 */
public final class OrderTotals {

    private OrderTotals() {
    }

    public static void recalculate(OrderEntity order, List<OrderItemEntity> items, BigDecimal discountAmount) {
        BigDecimal gross = BigDecimal.ZERO;
        for (OrderItemEntity item : items) {
            item.setGrossLineAmount(MoneyMath.lineAmount(item.getQuantity(), item.getUnitPrice()));
            gross = gross.add(item.getGrossLineAmount());
        }
        gross = MoneyMath.money(gross);
        BigDecimal discount = MoneyMath.money(discountAmount == null ? BigDecimal.ZERO : discountAmount);
        if (discount.compareTo(gross) > 0) {
            discount = gross;
        }
        List<BigDecimal> shares = MoneyMath.prorate(discount,
                items.stream().map(OrderItemEntity::getGrossLineAmount).toList());
        for (int i = 0; i < items.size(); i++) {
            items.get(i).setLineDiscountAmount(shares.get(i));
        }
        order.setGrossAmount(gross);
        order.setDiscountAmount(items.isEmpty() ? MoneyMath.money(BigDecimal.ZERO) : discount);
    }
}
