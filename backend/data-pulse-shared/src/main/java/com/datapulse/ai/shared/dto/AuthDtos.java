package com.datapulse.ai.shared.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/** Request/response payloads for the authentication endpoints. */
public final class AuthDtos {

    private AuthDtos() {}

    public record SignupRequest(
            @NotBlank(message = "Name is required") String name,
            @NotBlank(message = "Email is required") @Email(message = "Email is invalid") String email,
            @NotBlank(message = "Password is required") @Size(min = 8, message = "Password must be at least 8 characters") String password,
            String phone,
            String accountType,
            String companyName,
            String inviteCode
    ) {}

    public record LoginRequest(
            @NotBlank(message = "Email is required") @Email(message = "Email is invalid") String email,
            @NotBlank(message = "Password is required") String password
    ) {}

    public record GoogleAuthRequest(
            @NotBlank(message = "idToken is required") String idToken,
            String accountType,
            String companyName,
            String inviteCode
    ) {}

    public record OtpSendRequest(
            @NotBlank(message = "Phone is required") String phone
    ) {}

    public record OtpVerifyRequest(
            @NotBlank(message = "Phone is required") String phone,
            @NotBlank(message = "OTP code is required") String code,
            String name,
            String accountType,
            String companyName,
            String inviteCode
    ) {}

    public record UserProfileResponse(
            UUID id,
            String name,
            String email,
            String phone,
            String role,
            UUID organizationId,
            String organizationName,
            String inviteCode
    ) {}

    public record AuthResponse(String token, UserProfileResponse user) {}
}
