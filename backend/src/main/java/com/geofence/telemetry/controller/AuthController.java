package com.geofence.telemetry.controller;

import com.geofence.telemetry.controller.dto.LoginRequest;
import com.geofence.telemetry.controller.dto.LoginResponse;
import com.geofence.telemetry.service.AuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(@RequestBody LoginRequest request) {
        AuthService.LoginResult result =
                authService.authenticate(request.username(), request.password());
        LoginResponse response =
                new LoginResponse(
                        result.accessToken(),
                        "Bearer",
                        result.expiresInSec(),
                        new LoginResponse.UserSummary(
                                result.user().username(), result.user().role().name()));
        return ResponseEntity.ok(response);
    }
}
