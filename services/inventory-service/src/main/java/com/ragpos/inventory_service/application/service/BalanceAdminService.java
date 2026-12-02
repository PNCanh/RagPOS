package com.ragpos.inventory_service.application.service;

import com.ragpos.common.money.MoneyMath;
import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.adapter.out.persistence.entity.InventoryBalanceEntity;
import com.ragpos.inventory_service.adapter.out.persistence.repository.InventoryBalanceRepository;
import com.ragpos.inventory_service.application.port.in.BalanceAdminUseCase;
import com.ragpos.inventory_service.application.query.BalanceView;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class BalanceAdminService implements BalanceAdminUseCase {

    private final InventoryBalanceRepository balances;

    public BalanceAdminService(InventoryBalanceRepository balances) {
        this.balances = balances;
    }

    @Override
    @Transactional
    public BalanceView initializeBalance(UUID tenantId, UUID productId, String unitCode, int quantityScale) {
        if (unitCode == null || unitCode.isBlank()) {
            throw DomainException.badRequest("UNIT_REQUIRED", "Sản phẩm phải có đơn vị tính.");
        }
        if (quantityScale < 0 || quantityScale > MoneyMath.QUANTITY_MAX_SCALE) {
            throw DomainException.badRequest("INVALID_SCALE", "Độ chính xác số lượng phải từ 0 đến 3.");
        }
        var existing = balances.findByTenantIdAndProductId(tenantId, productId);
        if (existing.isPresent()) {
            InventoryBalanceEntity row = existing.get();
            if (!row.getUnitCode().equalsIgnoreCase(unitCode.trim()) || row.getQuantityScale() != quantityScale) {
                throw DomainException.conflict("UNIT_MISMATCH",
                        "Sản phẩm đã có số dư với đơn vị tính khác; không đổi đơn vị sau khi đã có giao dịch.");
            }
            return BalanceMapper.toView(row);
        }
        InventoryBalanceEntity row = new InventoryBalanceEntity();
        row.setTenantId(tenantId);
        row.setProductId(productId);
        row.setUnitCode(unitCode.trim());
        row.setQuantityScale((short) quantityScale);
        try {
            return BalanceMapper.toView(balances.saveAndFlush(row));
        } catch (DataIntegrityViolationException raced) {
            // Two concurrent creations: the first insert wins, return it.
            return balances.findByTenantIdAndProductId(tenantId, productId)
                    .map(BalanceMapper::toView)
                    .orElseThrow(() -> raced);
        }
    }

    @Override
    @Transactional
    public BalanceView setMinimumQuantity(UUID tenantId, UUID productId, BigDecimal minimumQuantity) {
        InventoryBalanceEntity row = balances.findByTenantIdAndProductId(tenantId, productId)
                .orElseThrow(() -> DomainException.notFound("BALANCE_NOT_FOUND", "Sản phẩm chưa có số dư tồn kho."));
        if (minimumQuantity != null) {
            if (minimumQuantity.signum() < 0) {
                throw DomainException.badRequest("INVALID_THRESHOLD", "Mức tồn tối thiểu không được âm.");
            }
            BigDecimal scaled = MoneyMath.quantity(minimumQuantity, row.getQuantityScale());
            if (scaled.compareTo(minimumQuantity) != 0) {
                throw DomainException.badRequest("INVALID_THRESHOLD",
                        "Mức tồn tối thiểu vượt quá độ chính xác của đơn vị tính (" + row.getQuantityScale() + " chữ số thập phân).");
            }
            row.setMinimumQuantity(scaled);
        } else {
            row.setMinimumQuantity(null);
        }
        return BalanceMapper.toView(balances.saveAndFlush(row));
    }
}
