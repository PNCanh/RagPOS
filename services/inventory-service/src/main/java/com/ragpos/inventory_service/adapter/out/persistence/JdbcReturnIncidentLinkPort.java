package com.ragpos.inventory_service.adapter.out.persistence;

import com.ragpos.inventory_service.application.port.out.ReturnIncidentLinkPort;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.util.UUID;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Primary
@Component
public class JdbcReturnIncidentLinkPort implements ReturnIncidentLinkPort {
    private final JdbcClient jdbc;

    public JdbcReturnIncidentLinkPort(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void validateIncidentForProduct(UUID tenant, UUID incident, UUID product) {
        if (jdbc.sql("""
                SELECT 1 FROM return_discrepancy_incidents WHERE tenant_id=:tenant AND incident_id=:id
                    AND product_id=:product AND linked_count_id IS NULL FOR UPDATE
                """).param("tenant",tenant).param("id",incident).param("product",product).query(Integer.class).optional().isEmpty())
            throw InventoryException.conflict("INVALID_RETURN_INCIDENT","Sự cố không hợp lệ hoặc đã kiểm kê.");
    }

    @Override
    public void attachCompletedCount(UUID tenant, UUID incident, UUID count) {
        if (jdbc.sql("""
                UPDATE return_discrepancy_incidents i SET linked_count_id=:count
                FROM stock_counts c WHERE i.tenant_id=:tenant AND i.incident_id=:id
                    AND c.tenant_id=i.tenant_id AND c.source_incident_id=i.incident_id
                    AND c.product_id=i.product_id AND c.count_id=:count
                    AND (i.linked_count_id IS NULL OR i.linked_count_id=:count)
                """).param("tenant",tenant).param("id",incident).param("count",count).update()!=1)
            throw InventoryException.conflict("INCIDENT_COUNT_CONFLICT","Không thể liên kết kết quả kiểm kê.");
    }
}
