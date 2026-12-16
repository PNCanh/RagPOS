package com.ragpos.inventory_service.adapter.in.web;

public record ServiceCallerIdentity(String serviceId) {

	public static final String REQUEST_ATTRIBUTE = ServiceCallerIdentity.class.getName();
}
