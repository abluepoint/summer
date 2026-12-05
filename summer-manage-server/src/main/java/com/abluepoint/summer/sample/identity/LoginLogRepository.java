package com.abluepoint.summer.sample.identity;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface LoginLogRepository extends JpaRepository<LoginLog, Long> {
    @Query("""
            select l from LoginLog l
            where (:pattern is null or lower(l.username) like :pattern escape '!'
                or lower(l.loginAddress) like :pattern escape '!')
              and (:result is null or l.result = :result)
            """)
    Page<LoginLog> search(String pattern, LoginLog.Result result, Pageable pageable);
}
