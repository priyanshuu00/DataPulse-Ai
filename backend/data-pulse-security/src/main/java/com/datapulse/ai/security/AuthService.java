package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.AuthProvider;
import com.datapulse.ai.core.domain.OrganizationAccount;
import com.datapulse.ai.core.domain.OtpCode;
import com.datapulse.ai.core.domain.UserAccount;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.domain.UserStatus;
import com.datapulse.ai.core.ports.OtpCodeRepositoryPort;
import com.datapulse.ai.core.ports.OrganizationRepositoryPort;
import com.datapulse.ai.core.ports.PasswordHasher;
import com.datapulse.ai.core.ports.SmsProvider;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import com.datapulse.ai.shared.dto.AuthDtos.AuthResponse;
import com.datapulse.ai.shared.dto.AuthDtos.GoogleAuthRequest;
import com.datapulse.ai.shared.dto.AuthDtos.LoginRequest;
import com.datapulse.ai.shared.dto.AuthDtos.OtpVerifyRequest;
import com.datapulse.ai.shared.dto.AuthDtos.SignupRequest;
import com.datapulse.ai.shared.dto.AuthDtos.UserProfileResponse;
import com.datapulse.ai.shared.exception.ConflictException;
import com.datapulse.ai.shared.exception.ForbiddenException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    private static final Duration OTP_TTL = Duration.ofMinutes(5);
    private static final String INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final UserRepositoryPort userRepository;
    private final OrganizationRepositoryPort organizationRepository;
    private final OtpCodeRepositoryPort otpCodeRepository;
    private final PasswordHasher passwordHasher;
    private final SmsProvider smsProvider;
    private final JwtService jwtService;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final SecureRandom random = new SecureRandom();

    public AuthService(UserRepositoryPort userRepository,
                       OrganizationRepositoryPort organizationRepository,
                       OtpCodeRepositoryPort otpCodeRepository,
                       PasswordHasher passwordHasher,
                       SmsProvider smsProvider,
                       JwtService jwtService,
                       GoogleTokenVerifier googleTokenVerifier) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.otpCodeRepository = otpCodeRepository;
        this.passwordHasher = passwordHasher;
        this.smsProvider = smsProvider;
        this.jwtService = jwtService;
        this.googleTokenVerifier = googleTokenVerifier;
    }

    public AuthResponse signup(SignupRequest request) {
        String email = normalizeEmail(request.email());
        if (userRepository.findByEmail(email).isPresent()) {
            throw new ConflictException("Email is already registered");
        }
        String phone = normalizePhone(request.phone());
        if (phone != null && userRepository.findByPhone(phone).isPresent()) {
            throw new ConflictException("Phone number is already registered");
        }

        UserRole role = parseAccountType(request.accountType());
        UUID organizationId = resolveOrganization(role, request.companyName(), request.inviteCode());

        UserAccount saved = userRepository.save(new UserAccount(
                UUID.randomUUID(),
                request.name().trim(),
                email,
                phone,
                passwordHasher.hash(request.password()),
                AuthProvider.EMAIL,
                role,
                organizationId,
                UserStatus.ACTIVE,
                Instant.now()
        ));
        return authResponse(saved);
    }

    public AuthResponse login(LoginRequest request) {
        UserAccount user = userRepository.findByEmail(normalizeEmail(request.email()))
                .orElseThrow(() -> new IllegalArgumentException("Invalid email or password"));

        if (user.passwordHash() == null || !passwordHasher.matches(request.password(), user.passwordHash())) {
            throw new IllegalArgumentException("Invalid email or password");
        }
        if (user.status() == UserStatus.SUSPENDED) {
            throw new ForbiddenException("Account is suspended");
        }
        return authResponse(user);
    }

    public AuthResponse google(GoogleAuthRequest request) {
        GoogleTokenVerifier.GoogleUser googleUser = googleTokenVerifier.verify(request.idToken());
        String email = normalizeEmail(googleUser.email());

        Optional<UserAccount> existing = userRepository.findByEmail(email);
        if (existing.isPresent()) {
            UserAccount user = existing.get();
            if (user.status() == UserStatus.SUSPENDED) {
                throw new ForbiddenException("Account is suspended");
            }
            return authResponse(user);
        }

        UserRole role = parseAccountType(request.accountType());
        UUID organizationId = resolveOrganization(role, request.companyName(), request.inviteCode());
        UserAccount saved = userRepository.save(new UserAccount(
                UUID.randomUUID(),
                googleUser.name() != null && !googleUser.name().isBlank() ? googleUser.name().trim() : email,
                email,
                null,
                null,
                AuthProvider.GOOGLE,
                role,
                organizationId,
                UserStatus.ACTIVE,
                Instant.now()
        ));
        return authResponse(saved);
    }

    public void sendOtp(String rawPhone) {
        String phone = requirePhone(rawPhone);
        String code = String.format("%06d", random.nextInt(1_000_000));
        Instant now = Instant.now();
        otpCodeRepository.save(new OtpCode(
                UUID.randomUUID(),
                phone,
                passwordHasher.hash(code),
                now.plus(OTP_TTL),
                false,
                now
        ));
        smsProvider.sendOtp(phone, code);
    }

    public AuthResponse verifyOtp(OtpVerifyRequest request) {
        String phone = requirePhone(request.phone());
        OtpCode otp = otpCodeRepository.findLatestUnusedByPhone(phone)
                .orElseThrow(() -> new IllegalArgumentException("No OTP request found for this phone"));
        if (otp.expiresAt().isBefore(Instant.now())) {
            throw new IllegalArgumentException("OTP has expired");
        }
        if (!passwordHasher.matches(request.code().trim(), otp.codeHash())) {
            throw new IllegalArgumentException("Invalid OTP code");
        }
        otpCodeRepository.save(new OtpCode(otp.id(), otp.phone(), otp.codeHash(),
                otp.expiresAt(), true, otp.createdAt()));

        Optional<UserAccount> existing = userRepository.findByPhone(phone);
        if (existing.isPresent()) {
            UserAccount user = existing.get();
            if (user.status() == UserStatus.SUSPENDED) {
                throw new ForbiddenException("Account is suspended");
            }
            return authResponse(user);
        }

        UserRole role = parseAccountType(request.accountType());
        UUID organizationId = resolveOrganization(role, request.companyName(), request.inviteCode());
        String name = request.name() != null && !request.name().isBlank()
                ? request.name().trim()
                : "User " + phone.substring(Math.max(0, phone.length() - 4));
        UserAccount saved = userRepository.save(new UserAccount(
                UUID.randomUUID(),
                name,
                null,
                phone,
                null,
                AuthProvider.PHONE,
                role,
                organizationId,
                UserStatus.ACTIVE,
                Instant.now()
        ));
        return authResponse(saved);
    }

    public UserProfileResponse me(UUID userId) {
        UserAccount user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));
        return profile(user);
    }

    private AuthResponse authResponse(UserAccount user) {
        String token = jwtService.generate(user.id(), user.role(), user.organizationId(), user.email(), user.phone());
        return new AuthResponse(token, profile(user));
    }

    private UserProfileResponse profile(UserAccount user) {
        OrganizationAccount organization = user.organizationId() == null
                ? null
                : organizationRepository.findById(user.organizationId()).orElse(null);
        String inviteCode = organization != null && user.role() == UserRole.COMPANY_ADMIN
                ? organization.inviteCode()
                : null;
        return new UserProfileResponse(
                user.id(),
                user.name(),
                user.email(),
                user.phone(),
                user.role().name(),
                organization != null ? organization.id() : null,
                organization != null ? organization.name() : null,
                inviteCode
        );
    }

    private UUID resolveOrganization(UserRole role, String companyName, String inviteCode) {
        switch (role) {
            case INDIVIDUAL:
                return null;
            case COMPANY_ADMIN:
                if (isBlank(companyName)) {
                    throw new IllegalArgumentException("Company name is required to create a company");
                }
                OrganizationAccount organization = organizationRepository.save(new OrganizationAccount(
                        UUID.randomUUID(), companyName.trim(), generateInviteCode(), Instant.now()));
                return organization.id();
            case COMPANY_EMPLOYEE:
                if (isBlank(inviteCode)) {
                    throw new IllegalArgumentException("Invite code is required to join a company");
                }
                return organizationRepository.findByInviteCode(inviteCode.trim().toUpperCase())
                        .orElseThrow(() -> new IllegalArgumentException("Invalid invite code"))
                        .id();
            default:
                throw new IllegalArgumentException("Unsupported account type: " + role);
        }
    }

    private String generateInviteCode() {
        for (int attempt = 0; attempt < 25; attempt++) {
            StringBuilder code = new StringBuilder("ORG-");
            for (int i = 0; i < 6; i++) {
                code.append(INVITE_ALPHABET.charAt(random.nextInt(INVITE_ALPHABET.length())));
            }
            String candidate = code.toString();
            if (organizationRepository.findByInviteCode(candidate).isEmpty()) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to generate a unique invite code");
    }

    private static UserRole parseAccountType(String accountType) {
        if (isBlank(accountType)) {
            return UserRole.INDIVIDUAL;
        }
        try {
            return UserRole.valueOf(accountType.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported account type: " + accountType);
        }
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase();
    }

    private static String normalizePhone(String phone) {
        if (isBlank(phone)) {
            return null;
        }
        return phone.replaceAll("[\\s-]", "");
    }

    private static String requirePhone(String phone) {
        String normalized = normalizePhone(phone);
        if (normalized == null) {
            throw new IllegalArgumentException("Phone is required");
        }
        return normalized;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
