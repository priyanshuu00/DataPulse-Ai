package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.OrganizationAccount;
import com.datapulse.ai.core.domain.OtpCode;
import com.datapulse.ai.core.domain.UserAccount;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {

    private StubUserRepository users;
    private StubOrganizationRepository organizations;
    private StubOtpCodeRepository otpCodes;
    private RecordingSmsProvider sms;
    private JwtService jwt;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        users = new StubUserRepository();
        organizations = new StubOrganizationRepository();
        otpCodes = new StubOtpCodeRepository();
        sms = new RecordingSmsProvider();
        jwt = new JwtService("unit-test-secret-0123456789-0123456789", 3600);
        GoogleTokenVerifier google = new GoogleTokenVerifier("") {
            @Override
            public GoogleUser verify(String idToken) {
                return new GoogleUser("google-sub", "google.user@acme.com", "Google User");
            }
        };
        authService = new AuthService(users, organizations, otpCodes, new StubPasswordHasher(), sms, jwt, google);
    }

    @Test
    @DisplayName("Individual signup creates an org-less INDIVIDUAL user with a valid token")
    void individualSignup() {
        AuthResponse response = authService.signup(signup("Alice", "Alice@Example.com", "INDIVIDUAL", null, null));

        assertEquals("INDIVIDUAL", response.user().role());
        assertNull(response.user().organizationId());
        assertEquals("alice@example.com", response.user().email());
        assertEquals(UserStatus.ACTIVE, users.findByEmail("alice@example.com").orElseThrow().status());
        assertTrue(jwt.verify(response.token()).isPresent());
    }

    @Test
    @DisplayName("Company admin signup creates an organization with a unique invite code")
    void companyAdminSignupCreatesOrganization() {
        AuthResponse response = authService.signup(signup("Admin", "admin@acme.com", "COMPANY_ADMIN", "Acme Corp", null));

        assertEquals("COMPANY_ADMIN", response.user().role());
        assertNotNull(response.user().organizationId());
        assertTrue(response.user().inviteCode().startsWith("ORG-"));

        UserProfileResponse me = authService.me(response.user().id());
        assertEquals("Acme Corp", me.organizationName());
        assertEquals(response.user().inviteCode(), me.inviteCode());
    }

    @Test
    @DisplayName("Employee signup with a valid invite code joins the company")
    void employeeSignupWithInviteCode() {
        AuthResponse admin = authService.signup(signup("Admin", "admin@acme.com", "COMPANY_ADMIN", "Acme Corp", null));

        AuthResponse employee = authService.signup(signup("Bob", "bob@acme.com", "COMPANY_EMPLOYEE", null,
                admin.user().inviteCode().toLowerCase()));

        assertEquals("COMPANY_EMPLOYEE", employee.user().role());
        assertEquals(admin.user().organizationId(), employee.user().organizationId());
        assertNull(employee.user().inviteCode(), "Invite codes are only exposed to company admins");
    }

    @Test
    @DisplayName("Employee signup with an unknown invite code is rejected")
    void employeeSignupWithInvalidInviteCode() {
        assertThrows(IllegalArgumentException.class,
                () -> authService.signup(signup("Bob", "bob@acme.com", "COMPANY_EMPLOYEE", null, "ORG-NOPE00")));
    }

    @Test
    @DisplayName("Duplicate email signup is rejected")
    void duplicateEmailRejected() {
        authService.signup(signup("Alice", "alice@example.com", "INDIVIDUAL", null, null));

        assertThrows(ConflictException.class,
                () -> authService.signup(signup("Alice 2", "alice@example.com", "INDIVIDUAL", null, null)));
    }

    @Test
    @DisplayName("Password login accepts the right password and rejects the wrong one")
    void login() {
        authService.signup(signup("Alice", "alice@example.com", "INDIVIDUAL", null, null));

        AuthResponse response = authService.login(new LoginRequest("alice@example.com", "password123"));
        assertNotNull(response.token());

        assertThrows(IllegalArgumentException.class,
                () -> authService.login(new LoginRequest("alice@example.com", "wrong-password")));
    }

    @Test
    @DisplayName("Suspended users cannot log in")
    void suspendedUserRejected() {
        authService.signup(signup("Alice", "alice@example.com", "INDIVIDUAL", null, null));
        users.suspend("alice@example.com");

        assertThrows(ForbiddenException.class,
                () -> authService.login(new LoginRequest("alice@example.com", "password123")));
    }

    @Test
    @DisplayName("Phone OTP creates a user and each code is single-use")
    void phoneOtpFlow() {
        authService.sendOtp("+91 90000 00001");
        assertEquals(1, sms.codes.size());
        String code = sms.codes.get(0);

        AuthResponse response = authService.verifyOtp(
                new OtpVerifyRequest("+91 90000 00001", code, "Phone User", "INDIVIDUAL", null, null));

        assertEquals("INDIVIDUAL", response.user().role());
        assertEquals("+919000000001", response.user().phone());
        assertTrue(jwt.verify(response.token()).isPresent());

        assertThrows(IllegalArgumentException.class, () -> authService.verifyOtp(
                new OtpVerifyRequest("+91 90000 00001", code, "Phone User", "INDIVIDUAL", null, null)));
    }

    @Test
    @DisplayName("Wrong OTP code is rejected")
    void wrongOtpRejected() {
        authService.sendOtp("+15550002");

        assertThrows(IllegalArgumentException.class, () -> authService.verifyOtp(
                new OtpVerifyRequest("+15550002", "000000", "Phone User", "INDIVIDUAL", null, null)));
    }

    @Test
    @DisplayName("Google sign-in creates a user when none exists")
    void googleCreatesUser() {
        AuthResponse response = authService.google(new GoogleAuthRequest("id-token", "INDIVIDUAL", null, null));

        assertEquals("google.user@acme.com", response.user().email());
        assertEquals("INDIVIDUAL", response.user().role());
        assertTrue(jwt.verify(response.token()).isPresent());
    }

    private static SignupRequest signup(String name, String email, String accountType,
                                        String companyName, String inviteCode) {
        return new SignupRequest(name, email, "password123", null, accountType, companyName, inviteCode);
    }

    static class StubUserRepository implements UserRepositoryPort {
        private final Map<UUID, UserAccount> users = new HashMap<>();

        @Override
        public UserAccount save(UserAccount user) {
            users.put(user.id(), user);
            return user;
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return Optional.ofNullable(users.get(id));
        }

        @Override
        public Optional<UserAccount> findByEmail(String email) {
            return users.values().stream().filter(u -> Objects.equals(u.email(), email)).findFirst();
        }

        @Override
        public Optional<UserAccount> findByPhone(String phone) {
            return users.values().stream().filter(u -> Objects.equals(u.phone(), phone)).findFirst();
        }

        @Override
        public List<UserAccount> findByOrganizationId(UUID organizationId) {
            return users.values().stream()
                    .filter(u -> Objects.equals(u.organizationId(), organizationId))
                    .toList();
        }

        void suspend(String email) {
            findByEmail(email).ifPresent(user -> users.put(user.id(), new UserAccount(
                    user.id(), user.name(), user.email(), user.phone(), user.passwordHash(),
                    user.authProvider(), user.role(), user.organizationId(), UserStatus.SUSPENDED,
                    user.createdAt())));
        }
    }

    static class StubOrganizationRepository implements OrganizationRepositoryPort {
        private final Map<UUID, OrganizationAccount> organizations = new HashMap<>();

        @Override
        public OrganizationAccount save(OrganizationAccount organization) {
            organizations.put(organization.id(), organization);
            return organization;
        }

        @Override
        public Optional<OrganizationAccount> findById(UUID id) {
            return Optional.ofNullable(organizations.get(id));
        }

        @Override
        public Optional<OrganizationAccount> findByInviteCode(String inviteCode) {
            return organizations.values().stream()
                    .filter(o -> Objects.equals(o.inviteCode(), inviteCode))
                    .findFirst();
        }
    }

    static class StubOtpCodeRepository implements OtpCodeRepositoryPort {
        private final Map<UUID, OtpCode> codes = new HashMap<>();

        @Override
        public OtpCode save(OtpCode otpCode) {
            codes.put(otpCode.id(), otpCode);
            return otpCode;
        }

        @Override
        public Optional<OtpCode> findLatestUnusedByPhone(String phone) {
            return codes.values().stream()
                    .filter(code -> Objects.equals(code.phone(), phone) && !code.used())
                    .max(Comparator.comparing(OtpCode::createdAt));
        }
    }

    static class StubPasswordHasher implements PasswordHasher {
        @Override
        public String hash(String rawPassword) {
            return "h:" + rawPassword;
        }

        @Override
        public boolean matches(String rawPassword, String passwordHash) {
            return passwordHash != null && passwordHash.equals("h:" + rawPassword);
        }
    }

    static class RecordingSmsProvider implements SmsProvider {
        final List<String> codes = new ArrayList<>();

        @Override
        public void sendOtp(String phone, String code) {
            codes.add(code);
        }
    }
}
