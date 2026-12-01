package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.core.domain.OrganizationAccount;
import com.datapulse.ai.core.ports.OrganizationRepositoryPort;
import com.datapulse.ai.infrastructure.entity.OrganizationEntity;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public class PostgresOrganizationRepository implements OrganizationRepositoryPort {

    private final SpringDataOrganizationRepository repository;

    public PostgresOrganizationRepository(SpringDataOrganizationRepository repository) {
        this.repository = repository;
    }

    @Override
    public OrganizationAccount save(OrganizationAccount organization) {
        OrganizationEntity entity = new OrganizationEntity();
        entity.setId(organization.id());
        entity.setName(organization.name());
        entity.setInviteCode(organization.inviteCode());
        entity.setCreatedAt(organization.createdAt());
        OrganizationEntity saved = repository.save(entity);
        return new OrganizationAccount(saved.getId(), saved.getName(), saved.getInviteCode(), saved.getCreatedAt());
    }

    @Override
    public Optional<OrganizationAccount> findById(UUID id) {
        return repository.findById(id).map(PostgresOrganizationRepository::toDomain);
    }

    @Override
    public Optional<OrganizationAccount> findByInviteCode(String inviteCode) {
        return repository.findByInviteCode(inviteCode).map(PostgresOrganizationRepository::toDomain);
    }

    private static OrganizationAccount toDomain(OrganizationEntity entity) {
        return new OrganizationAccount(entity.getId(), entity.getName(), entity.getInviteCode(), entity.getCreatedAt());
    }
}
