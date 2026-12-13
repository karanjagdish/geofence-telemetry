package com.geofence.telemetry.service;

import com.geofence.telemetry.common.ApiException;
import com.geofence.telemetry.common.ProblemCode;
import com.geofence.telemetry.security.AuthenticatedUser;
import com.geofence.telemetry.security.JwtTokenService;
import com.geofence.telemetry.security.UserCredentialStore;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final UserCredentialStore userCredentialStore;
    private final JwtTokenService jwtTokenService;

    public AuthService(UserCredentialStore userCredentialStore, JwtTokenService jwtTokenService) {
        this.userCredentialStore = userCredentialStore;
        this.jwtTokenService = jwtTokenService;
    }

    public LoginResult authenticate(String username, String password) {
        AuthenticatedUser user =
                userCredentialStore
                        .authenticate(username, password)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                ProblemCode.UNAUTHENTICATED,
                                                "Invalid username or password"));
        JwtTokenService.IssuedToken token = jwtTokenService.issueToken(user);
        return new LoginResult(token.accessToken(), token.expiresInSec(), user);
    }

    public record LoginResult(String accessToken, long expiresInSec, AuthenticatedUser user) {}
}
