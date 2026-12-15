package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import com.abluepoint.summer.sample.authorization.AuthorizationAuditStore;
import com.abluepoint.summer.sample.authorization.AuthorizationChangeEventService;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.sample.enterprise.CustomerTenant;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Resource;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class PersonalCustomerAuthorization {
  private final JpaQueries db;
  private final PermissionResourceAssociations associations;
  private final AuthorizationAuditStore audit;
  private final AuthorizationChangeEventService events;

  PersonalCustomerAuthorization(JpaQueries db, PermissionResourceAssociations associations,
      AuthorizationAuditStore audit, AuthorizationChangeEventService events) {
    this.db = db;
    this.associations = associations;
    this.audit = audit;
    this.events = events;
  }

  /** Personal customers start with identity projections only, never the enterprise administrator role. */
  @EventListener
  @Transactional(propagation = Propagation.MANDATORY)
  public void initializePersonal(CustomerTenant.PersonalCreated created) {
    var domain = Domain.enterprise(created.customerId());
    String key = domain.key(), group = ManagedAuthorizationBootstrap.managementGroup(domain), permission = UUID.randomUUID().toString();
    String requestId = "customer-" + UUID.randomUUID();
    db.update("insert into summer_authorization_domain(domain_key,engine_mode,revision) values (?,'MANAGED',0)", key);
    db.update("""
        insert into summer_authorization_installation(operation_id,domain_key,actor,provenance_hash,request_id)
        values (?,?,?,?,?)
        """, created.customerId(), key, created.subject(),
        org.apache.commons.codec.digest.DigestUtils.sha256Hex(key + ":" + created.subject()), requestId);
    db.update("insert into summer_permission_group values (?,?,null,'个人客户',0,1)", key, group);
    db.update("insert into summer_permission_identity values (?,?,'AUTHENTICATED','INTERFACE')", key, permission);
    db.update("""
        insert into summer_permission values
        (?,?,'AUTHENTICATED','身份与导航',null,'INTERFACE','AUTHENTICATED',?,'ACTIVE',1)
        """, key, permission, group);
    var endpoints = db.queryForList("""
        select normalized_path,resource_id from summer_interface_resource
        where active=true and configurable=true and domain_kind='ENTERPRISE'
        and source='MVC' and application_id='application' and http_method='GET'
        and handler_provenance like 'com.abluepoint.summer.sample.authorization.api.permission.PermissionAccessController@%'
        and normalized_path in ('/api/v1/enterprises/{enterpriseId}/authorization/navigation',
                                '/api/v1/enterprises/{enterpriseId}/authorization/operations')
        """);
    if (endpoints.size() != 2 || endpoints.getFirst().get("normalized_path").equals(endpoints.getLast().get("normalized_path")))
      throw new IllegalStateException("Customer tenant navigation resources unavailable");
    for (var endpoint : endpoints)
      associations.bind(domain, permission, new Resource(
          endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    db.update("insert into summer_permission_bootstrap values (?,CURRENT_TIMESTAMP(6))", key);
    audit.mutation(key, created.customerId(), "MANAGED_INITIALIZED", requestId, created.subject());
    events.enqueue(domain, "CUSTOMER", created.customerId(), "MANAGED_INITIALIZED", 1, requestId);
  }
}
