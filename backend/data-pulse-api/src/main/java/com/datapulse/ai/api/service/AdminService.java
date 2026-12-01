package com.datapulse.ai.api.service;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.OrganizationAccount;
import com.datapulse.ai.core.domain.UserAccount;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.domain.UserStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.OrganizationRepositoryPort;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import com.datapulse.ai.security.AuthPrincipal;
import com.datapulse.ai.security.DatasetScope;
import com.datapulse.ai.security.SecurityUtils;
import com.datapulse.ai.shared.dto.AdminDtos.AdminDatasetResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminOverviewResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminUserResponse;
import com.datapulse.ai.shared.dto.AdminDtos.InviteCodeResponse;
import com.datapulse.ai.shared.exception.ForbiddenException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Tenant-scoped company administration; every operation is pinned to the caller's organization. */
@Service
public class AdminService {

    private static final String INVITE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final UserRepositoryPort userRepository;
    private final OrganizationRepositoryPort organizationRepository;
    private final DatasetRepository datasetRepository;
    private final SecureRandom random = new SecureRandom();

    public AdminService(UserRepositoryPort userRepository,
                        OrganizationRepositoryPort organizationRepository,
                        DatasetRepository datasetRepository) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.datasetRepository = datasetRepository;
    }

    public AdminOverviewResponse getOverview() {
        AuthPrincipal admin = requireAdmin();
        OrganizationAccount organization = requireOrganization(admin);
        List<UserAccount> members = userRepository.findByOrganizationId(organization.id());
        List<Dataset> datasets = DatasetScope.visibleDatasets(datasetRepository, admin);
        List<DatasetVersion> versions = DatasetScope.visibleVersions(datasetRepository, admin);

        long activeMembers = members.stream().filter(user -> user.status() == UserStatus.ACTIVE).count();
        long totalRows = versions.stream().mapToLong(version -> version.rowCount() != null ? version.rowCount() : 0L).sum();
        long totalStorage = versions.stream()
                .mapToLong(version -> version.storageObject() != null ? version.storageObject().size() : 0L)
                .sum();

        return new AdminOverviewResponse(
                organization.id(),
                organization.name(),
                organization.inviteCode(),
                members.size(),
                activeMembers,
                members.size() - activeMembers,
                datasets.size(),
                totalRows,
                totalStorage
        );
    }

    public List<AdminUserResponse> getUsers() {
        AuthPrincipal admin = requireAdmin();
        Map<UUID, Long> datasetCounts = DatasetScope.visibleDatasets(datasetRepository, admin).stream()
                .filter(dataset -> dataset.ownerId() != null)
                .collect(Collectors.groupingBy(Dataset::ownerId, Collectors.counting()));

        return userRepository.findByOrganizationId(admin.organizationId()).stream()
                .sorted(Comparator.comparing(UserAccount::createdAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(user -> mapUser(user, datasetCounts.getOrDefault(user.id(), 0L)))
                .toList();
    }

    public AdminUserResponse updateUserStatus(UUID userId, String rawStatus) {
        AuthPrincipal admin = requireAdmin();
        UserStatus status = parseStatus(rawStatus);

        UserAccount target = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User", userId));
        if (!admin.organizationId().equals(target.organizationId())) {
            throw new ForbiddenException("You do not have access to this user");
        }
        if (status == UserStatus.SUSPENDED && admin.id().equals(userId)) {
            throw new IllegalArgumentException("You cannot suspend your own account");
        }

        UserAccount saved = userRepository.save(new UserAccount(
                target.id(),
                target.name(),
                target.email(),
                target.phone(),
                target.passwordHash(),
                target.authProvider(),
                target.role(),
                target.organizationId(),
                status,
                target.createdAt()
        ));

        long datasetCount = DatasetScope.visibleDatasets(datasetRepository, admin).stream()
                .filter(dataset -> userId.equals(dataset.ownerId()))
                .count();
        return mapUser(saved, datasetCount);
    }

    public InviteCodeResponse regenerateInviteCode() {
        AuthPrincipal admin = requireAdmin();
        OrganizationAccount organization = requireOrganization(admin);
        OrganizationAccount saved = organizationRepository.save(new OrganizationAccount(
                organization.id(),
                organization.name(),
                generateInviteCode(),
                organization.createdAt()
        ));
        return new InviteCodeResponse(saved.inviteCode());
    }

    public List<AdminDatasetResponse> getDatasets() {
        AuthPrincipal admin = requireAdmin();
        Map<UUID, UserAccount> owners = userRepository.findByOrganizationId(admin.organizationId()).stream()
                .collect(Collectors.toMap(UserAccount::id, Function.identity(), (first, second) -> first));
        Map<UUID, DatasetVersion> latestVersions = DatasetScope.visibleVersions(datasetRepository, admin).stream()
                .collect(Collectors.toMap(
                        DatasetVersion::datasetId,
                        Function.identity(),
                        (first, second) -> isNewer(first, second) ? first : second
                ));

        return DatasetScope.visibleDatasets(datasetRepository, admin).stream()
                .sorted(Comparator.comparing(Dataset::createdAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(dataset -> {
                    DatasetVersion latest = latestVersions.get(dataset.id());
                    UserAccount owner = dataset.ownerId() != null ? owners.get(dataset.ownerId()) : null;
                    return new AdminDatasetResponse(
                            dataset.id(),
                            dataset.name(),
                            dataset.ownerId(),
                            owner != null ? owner.name() : null,
                            owner != null ? owner.email() : null,
                            owner != null ? owner.phone() : null,
                            latest != null && latest.status() != null ? latest.status().name() : "READY",
                            latest != null ? latest.rowCount() : null,
                            dataset.createdAt()
                    );
                })
                .toList();
    }

    private AuthPrincipal requireAdmin() {
        AuthPrincipal user = SecurityUtils.currentUser();
        if (user.role() != UserRole.COMPANY_ADMIN) {
            throw new ForbiddenException("Company admin access required");
        }
        if (user.organizationId() == null) {
            throw new ForbiddenException("No organization is associated with this account");
        }
        return user;
    }

    private OrganizationAccount requireOrganization(AuthPrincipal admin) {
        return organizationRepository.findById(admin.organizationId())
                .orElseThrow(() -> new ResourceNotFoundException("Organization", admin.organizationId()));
    }

    private static AdminUserResponse mapUser(UserAccount user, long datasetCount) {
        return new AdminUserResponse(
                user.id(),
                user.name(),
                user.email(),
                user.phone(),
                user.authProvider().name(),
                user.role().name(),
                user.status().name(),
                datasetCount,
                user.createdAt()
        );
    }

    private static boolean isNewer(DatasetVersion candidate, DatasetVersion current) {
        Instant candidateAt = candidate.createdAt();
        Instant currentAt = current.createdAt();
        return candidateAt != null && (currentAt == null || candidateAt.isAfter(currentAt));
    }

    private static UserStatus parseStatus(String rawStatus) {
        try {
            return UserStatus.valueOf(rawStatus.trim().toUpperCase());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Status must be ACTIVE or SUSPENDED");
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
}
