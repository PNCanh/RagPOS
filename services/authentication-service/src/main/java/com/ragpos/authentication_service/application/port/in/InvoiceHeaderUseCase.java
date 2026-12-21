package com.ragpos.authentication_service.application.port.in;

import java.util.UUID;

/**
 * Reads what a printed invoice shows about the store and the staff member who issued it.
 */
public interface InvoiceHeaderUseCase {

    /**
     * @param issuedBy user who created the order; looked up only inside the caller's tenant
     */
    InvoiceHeaderView getInvoiceHeader(String rawAccessToken, UUID issuedBy);

    /**
     * @param issuedByName null when {@code issuedBy} is not a user of the caller's tenant
     */
    record InvoiceHeaderView(
            String businessName,
            String taxCode,
            String address,
            String issuedByName
    ) {
    }
}
