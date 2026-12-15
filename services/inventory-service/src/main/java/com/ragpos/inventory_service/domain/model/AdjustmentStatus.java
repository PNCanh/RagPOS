package com.ragpos.inventory_service.domain.model;

/**
 * Lifecycle status of a stock count discrepancy adjustment request (SC04, SC12-SC18).
 */
public enum AdjustmentStatus {
	PENDING,
	APPROVED,
	REJECTED,
	WITHDRAWN;

	public boolean isTerminal() {
		return this != PENDING;
	}

	public boolean canTransitionTo(AdjustmentStatus target) {
		if (target == null || this != PENDING) {
			return false;
		}
		return target == APPROVED || target == REJECTED || target == WITHDRAWN;
	}
}
