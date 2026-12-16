package com.ragpos.inventory_service.application.command;

import com.ragpos.common.web.DomainException;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.Found;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.NotFound;
import com.ragpos.inventory_service.application.port.out.OrderPaymentStateClient.PaymentStateResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.CommitResult;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ExpiryCandidate;
import com.ragpos.inventory_service.application.port.out.ReservationStore.GuaranteeCommand;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationLine;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReservationView;
import com.ragpos.inventory_service.application.port.out.ReservationStore.ReserveCommand;
import com.ragpos.inventory_service.domain.service.InventoryRules;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Sales ⇄ Inventory stock holds (design 06 §2 steps 3, 4, 6, 7). Validates requests, delegates the transactional
 * work to {@link ReservationStore}, and decides from the order's payment state whether an overdue hold may expire.
 */
@Service
public class ManageReservations {

	private static final Logger log = LoggerFactory.getLogger(ManageReservations.class);

	static final int MAX_LINES = 500;
	static final int MAX_KEY_LENGTH = 128;
	static final int MAX_SOURCE_LENGTH = 50;
	static final int MAX_REASON_LENGTH = 500;

	private final ReservationStore store;
	private final OrderPaymentStateClient orderPaymentState;
	private final int holdMinutes;

	public ManageReservations(
			ReservationStore store,
			OrderPaymentStateClient orderPaymentState,
			@Value("${inventory.reservation.hold-minutes:15}") int holdMinutes) {
		if (holdMinutes <= 0) {
			throw new IllegalStateException("inventory.reservation.hold-minutes must be positive");
		}
		this.store = store;
		this.orderPaymentState = orderPaymentState;
		this.holdMinutes = holdMinutes;
	}

	public record ReserveRequest(UUID orderId, List<ReservationLine> lines) {
	}

	public ReservationView reserve(UUID tenantId, UUID actorUserId, String sourceService, String idempotencyKey,
								   ReserveRequest request) {
		String key = requireKey(idempotencyKey);
		if (request == null || request.orderId() == null) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu orderId.", Map.of("orderId", "orderId là bắt buộc."));
		}
		List<ReservationLine> lines = normalizeLines(request.lines());
		return store.reserve(new ReserveCommand(tenantId, actorUserId, source(sourceService), key,
				request.orderId(), lines, holdMinutes));
	}

	public ReservationView get(UUID tenantId, UUID reservationId) {
		return store.find(tenantId, reservationId)
				.orElseThrow(() -> DomainException.notFound("RESERVATION_NOT_FOUND", "Không tìm thấy phiếu giữ hàng."));
	}

	public ReservationView release(UUID tenantId, UUID actorUserId, String sourceService, UUID reservationId, String reason) {
		return store.release(tenantId, reservationId, normalizeReason(reason), actorUserId, source(sourceService));
	}

	public ReservationView guarantee(UUID tenantId, UUID actorUserId, String sourceService, UUID reservationId,
									 UUID orderId, UUID operationId) {
		requireOrderId(orderId);
		return store.guarantee(new GuaranteeCommand(tenantId, actorUserId, source(sourceService), reservationId,
				orderId, operationId));
	}

	public CommitResult commit(UUID tenantId, UUID actorUserId, String sourceService, UUID reservationId, UUID orderId) {
		requireOrderId(orderId);
		return store.commit(new CommitCommand(tenantId, actorUserId, source(sourceService), reservationId, orderId));
	}

	/** One scheduler pass. Each hold is decided independently so one failure never blocks the rest. */
	public int expireOverdue(int batchSize) {
		int expired = 0;
		for (ExpiryCandidate candidate : store.findExpiryCandidates(batchSize)) {
			try {
				if (processExpiryCandidate(candidate)) {
					expired++;
				}
			} catch (RuntimeException ex) {
				log.warn("Could not process overdue reservation {}: {}", candidate.reservationId(), ex.getMessage());
			}
		}
		return expired;
	}

	/** Expires only when the order has no payment in flight and is AWAITING_PAYMENT or CANCELLED (design 06 D11). */
	public boolean processExpiryCandidate(ExpiryCandidate candidate) {
		PaymentStateResult state = orderPaymentState.paymentState(candidate.tenantId(), candidate.orderId());
		if (state instanceof Found found && mayExpire(found)) {
			return store.expireIfDue(candidate.tenantId(), candidate.reservationId());
		}
		if (state instanceof NotFound) {
			log.warn("Order {} of overdue reservation {} is unknown to order-service; flagged for reconciliation",
					candidate.orderId(), candidate.reservationId());
			store.markChecked(candidate.tenantId(), candidate.reservationId(), true);
			return false;
		}
		store.markChecked(candidate.tenantId(), candidate.reservationId(), false);
		return false;
	}

	static boolean mayExpire(Found state) {
		return "NONE".equals(state.paymentState())
				&& ("AWAITING_PAYMENT".equals(state.orderStatus()) || "CANCELLED".equals(state.orderStatus()));
	}

	private static List<ReservationLine> normalizeLines(List<ReservationLine> raw) {
		if (raw == null || raw.isEmpty()) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Đơn giữ hàng phải có ít nhất một dòng.",
					Map.of("lines", "lines không được rỗng."));
		}
		if (raw.size() > MAX_LINES) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Quá nhiều dòng trong một lần giữ hàng.",
					Map.of("lines", "Tối đa " + MAX_LINES + " dòng."));
		}
		Set<UUID> products = new HashSet<>();
		Set<UUID> items = new HashSet<>();
		List<ReservationLine> lines = new ArrayList<>(raw.size());
		for (int i = 0; i < raw.size(); i++) {
			ReservationLine line = raw.get(i);
			String field = "lines[" + i + "]";
			if (line == null || line.orderItemId() == null || line.productId() == null || line.quantity() == null) {
				throw DomainException.badRequest("VALIDATION_ERROR", "Dòng giữ hàng thiếu thông tin.",
						Map.of(field, "orderItemId, productId và quantity là bắt buộc."));
			}
			BigDecimal quantity = line.quantity();
			if (quantity.signum() <= 0 || quantity.stripTrailingZeros().scale() > 3
					|| quantity.compareTo(InventoryRules.MAX_NUMERIC_18_3) > 0) {
				throw DomainException.badRequest("INVALID_QUANTITY", "Số lượng giữ hàng không hợp lệ.",
						Map.of(field + ".quantity", "Số lượng phải > 0, tối đa 3 chữ số thập phân."));
			}
			if (!products.add(line.productId()) || !items.add(line.orderItemId())) {
				throw DomainException.badRequest("DUPLICATE_LINE", "Mỗi sản phẩm và mỗi dòng đơn chỉ được xuất hiện một lần.",
						Map.of(field, "Trùng productId hoặc orderItemId."));
			}
			lines.add(new ReservationLine(line.orderItemId(), line.productId(), quantity));
		}
		return lines;
	}

	private static String requireKey(String raw) {
		if (raw == null || raw.isBlank()) {
			throw DomainException.badRequest("MISSING_IDEMPOTENCY_KEY", "Thiếu header Idempotency-Key.");
		}
		String key = raw.trim();
		if (key.length() > MAX_KEY_LENGTH) {
			throw DomainException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key tối đa 128 ký tự.");
		}
		return key;
	}

	private static void requireOrderId(UUID orderId) {
		if (orderId == null) {
			throw DomainException.badRequest("VALIDATION_ERROR", "Thiếu orderId.", Map.of("orderId", "orderId là bắt buộc."));
		}
	}

	private static String normalizeReason(String reason) {
		if (reason == null || reason.isBlank()) {
			return null;
		}
		String trimmed = reason.trim();
		return trimmed.length() > MAX_REASON_LENGTH ? trimmed.substring(0, MAX_REASON_LENGTH) : trimmed;
	}

	private static String source(String sourceService) {
		if (sourceService == null || sourceService.isBlank()) {
			return "unknown";
		}
		return sourceService.length() > MAX_SOURCE_LENGTH ? sourceService.substring(0, MAX_SOURCE_LENGTH) : sourceService;
	}
}
