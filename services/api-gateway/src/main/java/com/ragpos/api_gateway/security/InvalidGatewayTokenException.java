package com.ragpos.api_gateway.security;

/**
 * Thrown when a gateway access token fails signature, issuer, expiration, or claim validation.
 */
public class InvalidGatewayTokenException extends RuntimeException {
	public InvalidGatewayTokenException(String message) {
		super(message);
	}

	public InvalidGatewayTokenException(String message, Throwable cause) {
		super(message, cause);
	}
}
