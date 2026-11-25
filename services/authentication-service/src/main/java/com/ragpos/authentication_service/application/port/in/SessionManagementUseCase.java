package com.ragpos.authentication_service.application.port.in;

public interface SessionManagementUseCase {

    AuthenticatedSessionResult refreshSession(String rawRefreshToken);

    void logout(String rawRefreshToken, String rawAccessToken);

    AuthenticatedUserView getCurrentUser(String rawAccessToken);
}
