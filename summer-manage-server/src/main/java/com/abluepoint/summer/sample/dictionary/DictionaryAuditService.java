package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
class DictionaryAuditService {
    private final CustomerAuditService audit;

    DictionaryAuditService(CustomerAuditService audit) {
        this.audit = audit;
    }

    void recordSuccess(String code, String action, String requestId, Authentication authentication) {
        audit.recordTenantResourceSuccess(Domain.platform().id(), "dictionary:" + code, action, requestId, authentication);
    }
}
