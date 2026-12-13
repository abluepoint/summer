package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.data.jpa.repository.BaseRepository;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;

interface MailTemplateRepository extends BaseRepository<MailTemplateEntity, Integer> {
    @Lock(LockModeType.PESSIMISTIC_READ)
    Optional<MailTemplateEntity> findSharedById(int id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<MailTemplateEntity> findLockedById(int id);
}
