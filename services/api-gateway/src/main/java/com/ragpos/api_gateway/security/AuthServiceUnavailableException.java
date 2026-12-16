package com.ragpos.api_gateway.security;

/**
 * Thrown when {@code authentication-service} is unreachable or returns an unexpected error during verification.
 */
public class AuthServiceUnavailableException extends RuntimeException {
	public AuthServiceUnavailableException(String message) {
		super(message);
	}

	public AuthServiceUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}
}
