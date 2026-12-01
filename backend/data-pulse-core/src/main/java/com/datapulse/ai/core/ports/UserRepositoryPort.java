package com.datapulse.ai.core.ports;

import com.datapulse.ai.core.domain.UserAccount;

import java.util.Optional;
import java.util.UUID;

public interface UserRepositoryPort {
    UserAccount save(UserAccount user);
    Optional<UserAccount> findById(UUID id);
    Optional<UserAccount> findByEmail(String email);
    Optional<UserAccount> findByPhone(String phone);
}
