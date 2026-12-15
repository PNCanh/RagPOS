package com.ragpos.inventory_service.domain.service;

import com.ragpos.inventory_service.domain.model.DiscrepancyReason;
import com.ragpos.inventory_service.domain.model.InventoryException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Pure domain timing, extension, cancellation, and discrepancy policy for Stock Count sessions (SC01-SC25).
 */
public final class StockCountPolicy {

	public static final Duration INITIAL_DURATION = Duration.ofMinutes(15);
	public static final Duration EXTENSION_STEP = Duration.ofMinutes(10);
	public static final int MAX_EXTENSIONS = 2;
	public static final Duration MAX_TOTAL_DURATION = Duration.ofMinutes(35);
	public static final Duration OVERDUE_PENDING_THRESHOLD = Duration.ofDays(3);

	private StockCountPolicy() {
	}

	public static Instant initialExpiresAt(Instant openedAt) {
		if (openedAt == null) {
			throw InventoryException.badRequest("INVALID_TIMESTAMP", "Thời điểm mở phiên không hợp lệ.");
		}
		return openedAt.plus(INITIAL_DURATION);
	}

	public static boolean isExpiredAt(Instant expiresAt, Instant now) {
		if (expiresAt == null || now == null) {
			throw InventoryException.badRequest("INVALID_TIMESTAMP", "Thông tin thời gian phiên không hợp lệ.");
		}
		return !now.isBefore(expiresAt);
	}

	public static Instant nextExpiresAt(
			Instant openedAt,
			Instant currentExpiresAt,
			int extensionCount,
			Instant now) {
		if (openedAt == null || currentExpiresAt == null || now == null) {
			throw InventoryException.badRequest("INVALID_TIMESTAMP", "Thông tin thời gian phiên không hợp lệ.");
		}
		if (!currentExpiresAt.isAfter(openedAt)) {
			throw InventoryException.badRequest(
					"INVALID_SESSION_TIMESTAMPS", "Hạn phiên phải lớn hơn thời điểm mở phiên.");
		}
		Instant hardMax = openedAt.plus(MAX_TOTAL_DURATION);
		if (currentExpiresAt.isAfter(hardMax)) {
			throw InventoryException.badRequest(
					"INVALID_SESSION_TIMESTAMPS", "Thời hạn hiện tại vượt quá giới hạn tối đa 35 phút.");
		}
		if (isExpiredAt(currentExpiresAt, now)) {
			throw InventoryException.conflict(
					"SESSION_EXPIRED", "Phiên kiểm kê đã hết hạn, không thể gia hạn.");
		}
		if (extensionCount < 0 || extensionCount >= MAX_EXTENSIONS) {
			throw InventoryException.conflict(
					"MAX_EXTENSIONS_REACHED", "Phiên kiểm kê đã đạt giới hạn tối đa 2 lần gia hạn.");
		}
		Instant candidate = currentExpiresAt.plus(EXTENSION_STEP);
		if (candidate.isAfter(hardMax)) {
			throw InventoryException.conflict(
					"MAX_EXTENSIONS_REACHED", "Thời hạn gia hạn vượt quá giới hạn tối đa 35 phút từ lúc mở phiên.");
		}
		return candidate;
	}

	/**
	 * SC12: OVERDUE only when elapsed is strictly greater than 3 full days (72h00m00s is NOT overdue).
	 */
	public static boolean isOverduePending(Instant createdAt, Instant now) {
		if (createdAt == null || now == null) {
			return false;
		}
		return Duration.between(createdAt, now).compareTo(OVERDUE_PENDING_THRESHOLD) > 0;
	}

	public static void validateDiscrepancyReason(BigDecimal delta, DiscrepancyReason reason, String detail) {
		if (delta == null || delta.compareTo(BigDecimal.ZERO) == 0) {
			return;
		}
		if (reason == null) {
			throw InventoryException.badRequest(
					"REASON_CODE_REQUIRED",
					"Khi có chênh lệch kiểm kê bắt buộc chọn lý do.",
					Map.of("reasonCode", "Mã lý do chênh lệch là bắt buộc."));
		}
		InventoryRules.validateRequiredReasonDetailIfOther(reason == DiscrepancyReason.OTHER, detail, "note");
	}

	/**
	 * SC03: Owner cancelling another employee's OPEN session MUST provide a non-blank reason.
	 */
	public static String validateCancelReason(boolean isOwner, boolean isSelfSession, String rawReason) {
		String normalized = InventoryRules.normalizeOptionalBounded(
				rawReason, 500, "reason", "Lý do hủy phiên kiểm kê");
		if (isOwner && !isSelfSession && normalized == null) {
			throw InventoryException.badRequest(
					"CANCEL_REASON_REQUIRED",
					"Chủ hộ khi hủy phiên kiểm kê của nhân viên khác bắt buộc nhập lý do.",
					Map.of("reason", "Vui lòng nhập lý do hủy phiên của nhân viên."));
		}
		return normalized;
	}
}
