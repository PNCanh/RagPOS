package com.ragpos.authentication_service.application.port.in;

public interface AuthenticatePasswordUseCase {

    AuthenticatedSessionResult loginWithPassword(LoginPasswordCommand command);

    record LoginPasswordCommand(
            String tenantCode,
            String identifier,
            String password
    ) {
    }
}
