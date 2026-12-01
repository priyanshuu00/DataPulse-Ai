package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.core.domain.UserAccount;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import com.datapulse.ai.infrastructure.entity.UserEntity;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PostgresUserRepository implements UserRepositoryPort {

    private final SpringDataUserRepository repository;

    public PostgresUserRepository(SpringDataUserRepository repository) {
        this.repository = repository;
    }

    @Override
    public UserAccount save(UserAccount user) {
        return toDomain(repository.save(toEntity(user)));
    }

    @Override
    public Optional<UserAccount> findById(UUID id) {
        return repository.findById(id).map(PostgresUserRepository::toDomain);
    }

    @Override
    public Optional<UserAccount> findByEmail(String email) {
        return repository.findByEmail(email).map(PostgresUserRepository::toDomain);
    }

    @Override
    public Optional<UserAccount> findByPhone(String phone) {
        return repository.findByPhone(phone).map(PostgresUserRepository::toDomain);
    }

    @Override
    public List<UserAccount> findByOrganizationId(UUID organizationId) {
        return repository.findByOrganizationId(organizationId).stream()
                .map(PostgresUserRepository::toDomain)
                .toList();
    }

    private static UserEntity toEntity(UserAccount user) {
        UserEntity entity = new UserEntity();
        entity.setId(user.id());
        entity.setName(user.name());
        entity.setEmail(user.email());
        entity.setPhone(user.phone());
        entity.setPasswordHash(user.passwordHash());
        entity.setAuthProvider(user.authProvider());
        entity.setRole(user.role());
        entity.setOrganizationId(user.organizationId());
        entity.setStatus(user.status());
        entity.setCreatedAt(user.createdAt());
        return entity;
    }

    private static UserAccount toDomain(UserEntity entity) {
        return new UserAccount(
                entity.getId(),
                entity.getName(),
                entity.getEmail(),
                entity.getPhone(),
                entity.getPasswordHash(),
                entity.getAuthProvider(),
                entity.getRole(),
                entity.getOrganizationId(),
                entity.getStatus(),
                entity.getCreatedAt()
        );
    }
}
