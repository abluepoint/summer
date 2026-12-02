package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.data.jpa.repository.BaseRepository;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface AuthUserRepository extends BaseRepository<AuthUser, Long> {
    Optional<AuthUser> findByUsername(String username);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AuthUser u where u.username = :username")
    Optional<AuthUser> lockByUsername(String username);
    List<AuthUser> findAllByOrderByUsernameAsc();
    boolean existsByUsername(String username);
}
