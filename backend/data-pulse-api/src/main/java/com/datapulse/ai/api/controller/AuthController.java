package com.datapulse.ai.api.controller;

import com.datapulse.ai.security.AuthService;
import com.datapulse.ai.security.SecurityUtils;
import com.datapulse.ai.shared.dto.AuthDtos.AuthResponse;
import com.datapulse.ai.shared.dto.AuthDtos.GoogleAuthRequest;
import com.datapulse.ai.shared.dto.AuthDtos.LoginRequest;
import com.datapulse.ai.shared.dto.AuthDtos.OtpSendRequest;
import com.datapulse.ai.shared.dto.AuthDtos.OtpVerifyRequest;
import com.datapulse.ai.shared.dto.AuthDtos.SignupRequest;
import com.datapulse.ai.shared.dto.AuthDtos.UserProfileResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(authService.signup(request));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

    @PostMapping("/google")
    public ResponseEntity<AuthResponse> google(@Valid @RequestBody GoogleAuthRequest request) {
        return ResponseEntity.ok(authService.google(request));
    }

    @PostMapping("/phone/send-otp")
    public ResponseEntity<Map<String, String>> sendOtp(@Valid @RequestBody OtpSendRequest request) {
        authService.sendOtp(request.phone());
        return ResponseEntity.ok(Map.of("message", "OTP sent"));
    }

    @PostMapping("/phone/verify-otp")
    public ResponseEntity<AuthResponse> verifyOtp(@Valid @RequestBody OtpVerifyRequest request) {
        return ResponseEntity.ok(authService.verifyOtp(request));
    }

    @GetMapping("/me")
    public ResponseEntity<UserProfileResponse> me() {
        return ResponseEntity.ok(authService.me(SecurityUtils.currentUser().id()));
    }
}
