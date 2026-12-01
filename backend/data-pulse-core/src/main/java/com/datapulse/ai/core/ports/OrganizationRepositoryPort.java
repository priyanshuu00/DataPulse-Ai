package com.datapulse.ai.core.ports;

import com.datapulse.ai.core.domain.OrganizationAccount;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationRepositoryPort {
    OrganizationAccount save(OrganizationAccount organization);
    Optional<OrganizationAccount> findById(UUID id);
    Optional<OrganizationAccount> findByInviteCode(String inviteCode);
}
