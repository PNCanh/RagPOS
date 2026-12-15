package com.ragpos.inventory_service.domain.model;

/**
 * Lifecycle status of a blind single-product stock count session (SC01-SC11, F13).
 */
public enum CountSessionStatus {
	OPEN,
	COMPLETED,
	CANCELLED,
	EXPIRED;

	public boolean isTerminal() {
		return this != OPEN;
	}

	public boolean canTransitionTo(CountSessionStatus target) {
		if (target == null || this != OPEN) {
			return false;
		}
		return target == COMPLETED || target == CANCELLED || target == EXPIRED;
	}
}
