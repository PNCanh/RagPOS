package com.ragpos.inventory_service.application.command;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.CreateCommand;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.LineInput;
import com.ragpos.inventory_service.application.port.out.ReturnReceiptStore.ReceiptView;
import java.math.BigDecimal;
import com.ragpos.inventory_service.domain.model.DamageReasonCode;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Receiving goods of an approved return (design 06 §2 step 10): input validation, then the transactional store. */
@Service
public class ManageReturnReceipts {

	static final int MAX_LINES = 200;
	static final int MAX_KEY_LENGTH = 128;
	static final int MAX_NOTE_LENGTH = 500;

	private final ReturnReceiptStore store;

	public ManageReturnReceipts(ReturnReceiptStore store) {
		this.store = store;
	}

	public record LineRequest(UUID returnItemId, BigDecimal sellableQuantity, BigDecimal damagedQuantity,
							  String conditionNote, BigDecimal receivedQuantity, DamageReasonCode damageReasonCode,
                              String damageReasonDetail) {
        public LineRequest(UUID item, BigDecimal sellable, BigDecimal damaged, String note) {
            this(item,sellable,damaged,note,null,null,null);
        }
	}

	public record ReceiveRequest(UUID returnId, String note, List<LineRequest> lines) {
	}

	public ReceiptView receive(UUID tenantId, UUID actorUserId, String idempotencyKey, ReceiveRequest request) {
		if (idempotencyKey == null || idempotencyKey.isBlank()) {
			throw DomainException.badRequest("MISSING_IDEMPOTENCY_KEY", "Thiếu header Idempotency-Key.");
		}
		String key = idempotencyKey.trim();
		if (key.length() > MAX_KEY_LENGTH) {
			throw DomainException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key tối đa 128 ký tự.");
		}
		if (request == null || request.returnId() == null) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu returnId.", Map.of("returnId", "returnId là bắt buộc."));
		}
		if (request.lines() == null || request.lines().isEmpty()) {
			throw DomainException.badRequest("RECEIPT_LINES_REQUIRED", "Chọn ít nhất một dòng hàng để nhận.");
		}
		if (request.lines().size() > MAX_LINES) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Tối đa " + MAX_LINES + " dòng mỗi phiếu.");
		}
		Set<UUID> seen = new HashSet<>();
		List<LineInput> lines = request.lines().stream().map(l -> {
			if (l == null || l.returnItemId() == null) {
				throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu returnItemId.");
			}
			if (!seen.add(l.returnItemId())) {
				throw DomainException.badRequest("RETURN_ITEM_DUPLICATED",
						"Mỗi dòng hàng chỉ được nhận một lần trong một phiếu.");
			}
			BigDecimal sellable = l.sellableQuantity() == null ? BigDecimal.ZERO : l.sellableQuantity();
			BigDecimal damaged = l.damagedQuantity() == null ? BigDecimal.ZERO : l.damagedQuantity();
			if (l.receivedQuantity() != null) {
                if (l.sellableQuantity() != null) throw DomainException.badRequest("INVALID_QUANTITY", "Chỉ nhập thực nhận và hỏng.");
                sellable = l.receivedQuantity().subtract(damaged);
            }
            String detail = clip(l.damageReasonDetail(), "damageReasonDetail");
            if (damaged.signum() > 0 && (l.damageReasonCode() == null ||
                    l.damageReasonCode() == DamageReasonCode.OTHER && detail == null)
                    || damaged.signum() == 0 && (l.damageReasonCode() != null || detail != null)) {
                throw DomainException.badRequest("INVALID_DAMAGE_REASON", "Chọn lý do cho hàng hỏng và mô tả nếu chọn Khác.");
            }
            if (sellable.signum() < 0 || damaged.signum() < 0) {
				throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng không được âm.");
			}
			return new LineInput(l.returnItemId(), sellable, damaged, clip(l.conditionNote(), "conditionNote"), l.damageReasonCode(), detail);
		}).toList();
		return store.create(new CreateCommand(tenantId, actorUserId, key, request.returnId(),
				clip(request.note(), "note"), lines, request.lines().stream().anyMatch(l -> l.receivedQuantity() != null)));
	}

	public ReceiptView get(UUID tenantId, UUID receiptId) {
		return store.find(tenantId, receiptId)
				.orElseThrow(() -> DomainException.notFound("RECEIPT_NOT_FOUND", "Không tìm thấy phiếu nhận hàng trả."));
	}

	public List<ReceiptView> list(UUID tenantId, UUID returnId) {
		return store.list(tenantId, returnId, 100);
	}

	public ReturnReceiptStore.Incident report(UUID tenant, UUID actor, String key, UUID receipt, ReturnReceiptStore.Report input) {
        if (key == null || key.isBlank() || key.length()>128 || input.receiptItemId()==null ||
                input.type()==null || clip(input.description(),"description")==null)
            throw DomainException.badRequest("INVALID_REPORT","Thiếu mã yêu cầu, dòng hàng, loại hoặc mô tả sự cố.");
        return store.report(tenant,actor,key.trim(),receipt,new ReturnReceiptStore.Report(
                input.receiptItemId(), input.type(), input.description().strip()));
    }

    public List<ReturnReceiptStore.Incident> incidents(UUID tenant, UUID receipt) {
        return store.incidents(tenant,receipt);
    }

    public com.ragpos.inventory_service.application.port.out.ReturnSalesPort.ReturnSnapshot source(UUID tenant, UUID id) {
        return store.source(tenant,id);
    }

    private static String clip(String text, String field) {
		if (text == null || text.isBlank()) {
			return null;
		}
		String trimmed = text.trim();
		if (trimmed.length() > MAX_NOTE_LENGTH) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Ghi chú tối đa " + MAX_NOTE_LENGTH + " ký tự.",
					Map.of(field, "Tối đa " + MAX_NOTE_LENGTH + " ký tự."));
		}
		return trimmed;
	}
}
