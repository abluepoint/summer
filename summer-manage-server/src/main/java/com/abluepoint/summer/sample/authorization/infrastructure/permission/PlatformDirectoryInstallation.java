package com.abluepoint.summer.sample.authorization.infrastructure.permission;

import com.abluepoint.summer.sample.authorization.application.permission.MenuPublicationState;
import com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionResourceAssociations;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.*;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** One-time enrollment for a migrated managed domain. A restart never restores a removed grant. */
@Component
@ConditionalOnProperty(name = "spring.flyway.enabled", havingValue = "true", matchIfMissing = true)
public class PlatformDirectoryInstallation {
  private static final Domain PLATFORM = Domain.platform();
  private final JpaQueries db;
  private final ManagedInterfaceResources resources;
  private final PermissionResourceAssociations associations;
  private final MenuPublicationState publication;

  public PlatformDirectoryInstallation(
      JpaQueries db,
      ManagedInterfaceResources resources,
      PermissionResourceAssociations associations,
      MenuPublicationState publication) {
    this.db = db;
    this.resources = resources;
    this.associations = associations;
    this.publication = publication;
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void install() {
    if (!lockManagedPlatform()) return;
    if (db.queryForObject(
                "select count(*) from summer_platform_directory_install where id=1", Integer.class)
            > 0) {
      if (db.queryForObject("select count(*) from summer_platform_directory_install where id=3", Integer.class) == 0) {
        resources.scan();
        installGroupAssignment();
      }
      return;
    }
    String role = administratorRole();
    // The scan commits in its own transaction. The subsequent binding query must see that commit.
    resources.scan();
    String group = "platform-directory";
    db.update(
        "insert into summer_permission_group values (?,?,null,'平台组织机构',0,1)",
        PLATFORM.key(),
        group);
    for (var entry :
        Map.of(
                "roster",
                "维护平台管理员名单",
                "view",
                "查看平台组织机构",
                "structure",
                "维护平台部门",
                "staff",
                "调配平台部门人员")
            .entrySet()) permission(entry.getKey(), entry.getValue(), "INTERFACE", role);
    permission("scope", "全部平台部门", "DATA", role);
    db.update(
        "insert into summer_permission_data_scope(domain_key,permission_id,scope_preset)"
            + " values(?,?,'PLATFORM_ALL_DEPARTMENTS')",
        PLATFORM.key(),
        "platform-directory-scope");
    for (String key : List.of("view", "structure", "staff"))
      db.update(
          "insert into"
              + " summer_permission_data_interface(domain_key,permission_id,interface_permission_id)"
              + " values(?,?,?)",
          PLATFORM.key(),
          "platform-directory-scope",
          "platform-directory-" + key);
    var endpoints =
        db.queryForList(
            """
            select http_method,normalized_path,resource_id from summer_interface_resource where active=true and configurable=true
            and domain_kind='PLATFORM' and application_id='application' and source='MVC' and handler_provenance like ?
            """,
            "com.abluepoint.summer.sample.authorization.api.permission.PlatformDirectoryController@%");
    for (var e : endpoints) {
      String method = e.get("http_method").toString(), path = e.get("normalized_path").toString();
      if (method.equals("HEAD") || path.equals("/api/v1/platform/administrators/user-groups/{id}")) continue;
      String key;
      if (path.startsWith("/api/v1/platform/administrators")) key = "roster";
      else if (path.endsWith("/candidates") || path.contains("/members/")) key = "staff";
      else if (method.equals("GET") && !path.endsWith("/deletion-impact")) key = "view";
      else key = "structure";
      var resource = new Resource(e.get("resource_id").toString(), "INTERFACE", "MVC");
      associations.bind(PLATFORM, "platform-directory-" + key, resource);
    }
    if (endpoints.isEmpty())
      throw new IllegalStateException("Platform directory endpoints missing");
    permission("organization-menu", "平台组织机构管理导航", "MENU", role);
    associations.bind(
        PLATFORM,
        "platform-directory-organization-menu",
        new Resource("platform/organization", "MENU", "MANAGEMENT"));
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update(
          "update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next,
          state.manifestVersion());
      menu("platform-management", null, "平台管理", 0, next);
      menu("platform/administrators", "platform-management", "平台管理员管理", 10, next);
      menu("platform/organization", "platform-management", "平台组织机构管理", 20, next);
      publication.published(next);
    }
    db.update(
        "update summer_authorization_domain set revision=revision+1 where domain_key=?",
        PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (1)");
    installGroupAssignment();
  }

  private void installGroupAssignment() {
    String resourceId = db.queryForObject("""
        select resource_id from summer_interface_resource where active=true and configurable=true
        and domain_kind='PLATFORM' and application_id='application' and source='MVC' and http_method='PUT'
        and normalized_path='/api/v1/platform/administrators/user-groups/{id}'
        and handler_provenance like 'com.abluepoint.summer.sample.authorization.api.permission.PlatformDirectoryController@%'
        """, String.class);
    permission("group-assignment", "为平台用户组分配管理员", "INTERFACE", administratorRole());
    associations.bind(PLATFORM, "platform-directory-group-assignment", new Resource(resourceId, "INTERFACE", "MVC"));
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (3)");
  }

  private boolean lockManagedPlatform() {
    var mode =
        db.queryForList(
            "select engine_mode from summer_authorization_domain where domain_key=? for update",
            String.class,
            PLATFORM.key());
    return mode.equals(List.of("MANAGED"));
  }

  private String administratorRole() {
    var roles =
        db.queryForList(
            """
            select r.role_id from summer_authorization_role r join summer_permission_role d on d.role_id=r.role_id
            where d.domain_key=? and r.code='PLATFORM:permission-administrator'
            """,
            String.class,
            PLATFORM.key());
    // Recovered domains may have a different role inventory. Never substitute an arbitrary role.
    return roles.isEmpty() ? null : roles.getFirst();
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installFileRepositories() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_file_repository_install", Integer.class);
    if (installed.contains(3)) {
      installProjectFileGrants(installed);
      return;
    }
    if (installed.contains(1)) {
      resources.scan();
      if (!installed.contains(2) && db.queryForObject("select count(*) from summer_permission where domain_key=? and permission_id='file-repositories-manage'",
          Integer.class, PLATFORM.key()) > 0) {
        String resource = db.queryForObject("""
            select resource_id from summer_interface_resource where active=true and configurable=true
            and domain_kind='PLATFORM' and application_id='application' and source='MVC' and http_method='PUT'
            and normalized_path='/api/v1/platform/file-repositories/{id}/credentials' and handler_provenance like ?
            """, String.class, "com.abluepoint.summer.sample.authorization.api.permission.FileRepositoryController@%");
        associations.bind(PLATFORM, "file-repositories-manage", new Resource(resource, "INTERFACE", "MVC"));
        db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
      }
      if (!installed.contains(2)) db.update("insert into summer_file_repository_install values (2)");
      migrateFileStoreManagerBindings();
      db.update("insert into summer_file_repository_install values (3)");
      installProjectFileGrants(installed);
      return;
    }
    installPlatformPage("file-repositories", ManagementConsumerMenus.FILE_REPOSITORIES.title(), "FileRepositoryController", 30);
    db.update("insert into summer_file_repository_install values (1),(2),(3)");
    installProjectFileGrants(installed);
  }

  private void installProjectFileGrants(List<Integer> installed) {
    if (installed.contains(11)) return;
    resources.scan();
    String path = "/api/v1/platform/file-repositories";
    var endpoints = db.queryForList("""
        select resource_id, http_method, normalized_path from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM' and application_id='application'
        and source='MVC' and handler_provenance like ?
        """, "com.abluepoint.summer.sample.authorization.api.permission.ProjectFileGrantController@%");
    for (var endpoint : endpoints) {
      String method = endpoint.get("http_method").toString();
      if ("HEAD".equals(method)) continue;
      boolean read = "GET".equals(method) && (path + "/{id}/project-files").equals(endpoint.get("normalized_path"));
      String source = db.queryForObject("""
          select resource_id from summer_interface_resource
          where active=true and configurable=true and domain_kind='PLATFORM' and application_id='application'
          and source='MVC' and http_method=? and normalized_path=? and handler_provenance like ?
          """, String.class, read ? "GET" : "PUT", read ? path : path + "/{id}/credentials",
          "com.abluepoint.summer.sample.authorization.api.permission.FileRepositoryController@%");
      copyBindings("INTERFACE", source, endpoint.get("resource_id").toString());
    }
    if (!endpoints.isEmpty()) {
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
      db.update("insert into summer_file_repository_install values (11)");
    }
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installFiles() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_file_repository_install", Integer.class);
    if (installed.contains(5)) return;
    if (!installed.contains(4)) {
      installPlatformPage("files", ManagementConsumerMenus.FILE_MANAGER.title(), "PlatformFileController", 40);
      db.update("insert into summer_file_repository_install values (4)");
    } else if (db.queryForObject("select count(*) from summer_permission where domain_key=? and permission_id='files-manage'",
        Integer.class, PLATFORM.key()) > 0) {
      resources.scan();
      String endpoint = db.queryForObject("""
          select resource_id from summer_interface_resource where active=true and configurable=true
          and domain_kind='PLATFORM' and application_id='application' and source='MVC' and http_method='DELETE'
          and normalized_path='/api/v1/platform/files/{id}/entries' and handler_provenance like ?
          """, String.class, "com.abluepoint.summer.sample.authorization.api.permission.PlatformFileController@%");
      associations.bind(PLATFORM, "files-manage", new Resource(endpoint, "INTERFACE", "MVC"));
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    }
    db.update("insert into summer_file_repository_install values (5)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installFileStoragePolicy() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_file_repository_install", Integer.class);
    if (!installed.contains(6)) {
      var page = ManagementConsumerMenus.FILE_STORAGE_POLICY;
      installPlatformPage("file-storage-policies", page.title(), "FileStoragePolicyController", ManagementConsumerMenus.defaultOrder(page));
      db.update("insert into summer_file_repository_install values (6)");
    }
    if (installed.containsAll(List.of(7, 8, 9, 10))) return;
    resources.scan();
    String root = "/api/v1/platform/file-storage-policies/";
    String lookup = """
        select resource_id from summer_interface_resource where active=true and configurable=true and domain_kind='PLATFORM'
        and application_id='application' and source='MVC' and http_method='PUT' and normalized_path=?
        and handler_provenance like 'com.abluepoint.summer.sample.authorization.api.permission.FileStoragePolicyController@%'
        """;
    String source = db.queryForObject(lookup, String.class, root + "avatar");
    if (!installed.contains(7)) {
      copyBindings("INTERFACE", source, db.queryForObject(lookup, String.class, root + "identity-document"));
      db.update("insert into summer_file_repository_install values (7)");
    }
    if (!installed.contains(8)) {
      copyBindings("INTERFACE", source, db.queryForObject(lookup, String.class, root + "application-icon"));
      db.update("insert into summer_file_repository_install values (8)");
    }
    if (!installed.contains(9)) {
      copyBindings("INTERFACE", source, db.queryForObject(lookup, String.class, root + "mail-template-images"));
      db.update("insert into summer_file_repository_install values (9)");
    }
    if (!installed.contains(10)) {
      copyBindings("INTERFACE", source, db.queryForObject(lookup, String.class, root + "system-logo"));
      db.update("insert into summer_file_repository_install values (10)");
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installUserGroups() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=2", Integer.class) > 0) return;
    installPlatformPage("user-groups", "平台用户组管理", "PlatformUserGroupController", 25);
    db.update("insert into summer_platform_directory_install values (2)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installUserManagement() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_platform_directory_install where id in (11,25,46)", Integer.class);
    if (installed.size() == 3) return;

    var directory = ManagementConsumerMenus.USER_DIRECTORY;
    var personal = ManagementConsumerMenus.PERSONAL_CENTER;
    var sessions = ManagementConsumerMenus.PERSONAL_SESSIONS;
    var devices = ManagementConsumerMenus.PERSONAL_DEVICES;
    db.update("""
        insert into summer_permission_group values (?,?,null,'用户管理',0,1)
        on duplicate key update version=version
        """, PLATFORM.key(), directory.id());
    if (!installed.contains(11)) installPersonalMenu(directory, personal, "访问个人中心");
    if (!installed.contains(25)) installPersonalMenu(directory, sessions, "访问会话管理");
    if (!installed.contains(46)) {
      installPersonalMenu(directory, devices, "访问设备管理");
      db.update("""
          update summer_permission set name='访问会话管理',version=version+1
          where domain_key=? and permission_id='user-management-personal-sessions' and name='访问设备与会话管理'
          """, PLATFORM.key());
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next, state.manifestVersion());
      menu(directory.id(), null, directory.title(), ManagementConsumerMenus.defaultOrder(directory), next);
      if (!installed.contains(11))
        menu(personal.id(), directory.id(), personal.title(), ManagementConsumerMenus.defaultOrder(personal), next);
      if (!installed.contains(25))
        menu(sessions.id(), directory.id(), sessions.title(), ManagementConsumerMenus.defaultOrder(sessions), next);
      if (!installed.contains(46))
        menu(devices.id(), directory.id(), devices.title(), ManagementConsumerMenus.defaultOrder(devices), next);
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    if (!installed.contains(11)) db.update("insert into summer_platform_directory_install values (11)");
    if (!installed.contains(25)) db.update("insert into summer_platform_directory_install values (25)");
    if (!installed.contains(46)) db.update("insert into summer_platform_directory_install values (46)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installSystemMessages() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=49", Integer.class) > 0) return;
    var directory = ManagementConsumerMenus.MESSAGE_DIRECTORY;
    var page = ManagementConsumerMenus.SYSTEM_MESSAGES;
    db.update("""
        insert into summer_permission_group values (?,?,null,?,0,1)
        on duplicate key update version=version
        """, PLATFORM.key(), directory.id(), directory.title());
    installPersonalMenu(directory, page, "访问系统消息");
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next, state.manifestVersion());
      int order = db.queryForObject(
          "select coalesce(max(sort_order),0) from summer_menu_manifest_item where menu_id='platform-management'",
          Integer.class);
      menu(directory.id(), null, directory.title(), order, next);
      menu(page.id(), directory.id(), page.title(), 0, next);
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (49)");
  }

  private void installPersonalMenu(ManagementConsumerMenus.Page directory, ManagementConsumerMenus.Page page, String label) {
    if (db.queryForObject("""
        select count(*) from summer_permission_resource
        where domain_key=? and resource_type='MENU' and resource_id=?
        """, Integer.class, PLATFORM.key(), page.id()) > 0) return;
    addPermission(directory.id(), page.id(), label, "MENU", null);
    String permission = directory.id() + "-" + page.id();
    db.update("update summer_permission set access_mode='AUTHENTICATED' where domain_key=? and permission_id=?",
        PLATFORM.key(), permission);
    associations.bind(PLATFORM, permission, new Resource(page.id(), "MENU", "MANAGEMENT"));
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installPlatformUsers() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=12", Integer.class) > 0) return;

    String group = "platform-users";
    String role = administratorRole();
    db.update("insert into summer_permission_group values (?,?,null,'平台用户管理',0,1)", PLATFORM.key(), group);
    Map<String, String> permissions = Map.of(
        "profile-read", "查看平台用户基本资料",
        "profile-write", "维护平台用户基本资料和头像",
        "contacts-read", "查看平台用户安全联系方式",
        "contacts-write", "维护平台用户安全联系方式",
        "password-reset", "重置平台用户密码",
        "sessions-read", "查看平台用户登录会话",
        "sessions-write", "撤销平台用户登录会话",
        "identity-read", "查看实名材料和实名档案",
        "identity-write", "审核平台用户实名认证");
    permissions.forEach((id, label) -> addPermission(group, id, label, "INTERFACE", role));

    resources.scan();
    var endpoints = db.queryForList("""
        select resource_id, handler_provenance from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM' and application_id='application'
          and source='MVC' and http_method<>'HEAD'
          and handler_provenance like 'com.abluepoint.summer.sample.identity.PlatformUserController@%'
        """);
    if (endpoints.size() != 15) throw new IllegalStateException("Platform user endpoints missing");
    for (var endpoint : endpoints) {
      String handler = endpoint.get("handler_provenance").toString();
      int arguments = handler.indexOf('(');
      String method = handler.substring(handler.lastIndexOf('.', arguments) + 1, arguments);
      String permission = switch (method) {
        case "profile", "avatar" -> "profile-read";
        case "saveProfile", "uploadAvatar", "deleteAvatar" -> "profile-write";
        case "contacts" -> "contacts-read";
        case "saveContacts" -> "contacts-write";
        case "resetPassword" -> "password-reset";
        case "sessions" -> "sessions-read";
        case "revokeSession" -> "sessions-write";
        case "identityQueue", "identityReview", "identityDocument" -> "identity-read";
        case "approveIdentity", "rejectIdentity" -> "identity-write";
        default -> throw new IllegalStateException("Unknown platform user handler: " + method);
      };
      associations.bind(PLATFORM, group + "-" + permission,
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    var identity = ManagementConsumerMenus.IDENTITY;
    var platform = ManagementConsumerMenus.PLATFORM_DIRECTORY;
    if (state.published() && db.update("""
        update summer_menu_manifest_item set title_key=?, parent_menu_id=?, sort_order=?
        where menu_id=? and manifest_version=?
        """, identity.title(), platform.id(), ManagementConsumerMenus.defaultOrder(identity),
        identity.id(), state.manifestVersion()) == 1) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      menu(platform.id(), null, platform.title(), ManagementConsumerMenus.defaultOrder(platform), next);
      db.update("""
          update summer_menu_domain_layout set parent_menu_id=null, sort_order=null, version=version+1
          where domain_key=? and menu_id=? and (parent_menu_id is not null or sort_order is not null)
          """, PLATFORM.key(), identity.id());
      publication.published(next);
    }

    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (12)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installPersonalManagement() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=4", Integer.class) > 0) return;
    installPlatformPage("personal-user-groups", ManagementConsumerMenus.PERSONAL_GROUPS.title(), "PersonalUserGroupController", 10);
    installPlatformPage("personal-roles", ManagementConsumerMenus.PERSONAL_ROLES.title(), "PersonalRoleController", 20);
    db.update("insert into summer_platform_directory_install values (4)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installEnterpriseInformation() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_platform_directory_install", Integer.class);
    if (!installed.contains(10)) renamePlatformEnterprisePage();
    if (installed.contains(6)) return;
    if (!installed.contains(5)) {
      var page = ManagementConsumerMenus.ENTERPRISE_INFO;
      installPlatformPage("enterprise-information", page.title(), "EnterpriseInformationController", ManagementConsumerMenus.defaultOrder(page));
      db.update("insert into summer_platform_directory_install values (5)");
    } else if (db.queryForObject("""
        select count(*) from summer_permission where domain_key=? and permission_id='enterprise-information-manage'
        """, Integer.class, PLATFORM.key()) > 0) {
      resources.scan();
      var ids = db.queryForList("""
          select resource_id from summer_interface_resource where active=true and configurable=true
          and domain_kind='PLATFORM' and application_id='application' and source='MVC' and handler_provenance like ?
          and ((http_method='DELETE' and normalized_path='/api/v1/platform/enterprise-information/{id}')
            or (http_method='POST' and normalized_path='/api/v1/platform/enterprise-information/{id}/disable'))
          """, String.class, "com.abluepoint.summer.sample.authorization.api.permission.EnterpriseInformationController@%");
      if (ids.size() != 2) throw new IllegalStateException("Enterprise lifecycle endpoints missing");
      for (String id : ids)
        associations.bind(PLATFORM, "enterprise-information-manage", new Resource(id, "INTERFACE", "MVC"));
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    }
    db.update("insert into summer_platform_directory_install values (6)");
  }

  private void renamePlatformEnterprisePage() {
    var page = ManagementConsumerMenus.ENTERPRISE_INFO;
    String oldTitle = "企业信息管理";
    publication.lock(PLATFORM);
    var state = publication.read();
    int changed = db.update("""
        update summer_permission_group set name=?,version=version+1
        where domain_key=? and group_id='enterprise-information' and name=?
        """, page.title(), PLATFORM.key(), oldTitle);
    changed += db.update("""
        update summer_permission set name=replace(name,?,?),version=version+1 where domain_key=?
        and ((permission_id='enterprise-information-menu' and name=?)
          or (permission_id='enterprise-information-view' and name=?)
          or (permission_id='enterprise-information-manage' and name=?))
        """, oldTitle, page.title(), PLATFORM.key(), oldTitle + "导航", "查看" + oldTitle, "维护" + oldTitle);
    if (state.published() && db.update("""
        update summer_menu_manifest_item set title_key=? where menu_id=? and title_key=? and manifest_version=?
        """, page.title(), page.id(), oldTitle, state.manifestVersion()) == 1) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      publication.published(next);
      changed++;
    }
    if (changed > 0)
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (10)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  @org.springframework.core.annotation.Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE - 1)
  public void installEnterpriseManagement() {
    if (!lockManagedPlatform()) return;
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=7", Integer.class) == 0)
      installEnterpriseMenus();
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=8", Integer.class) == 0)
      installEnterpriseDirectoryOperations();
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=9", Integer.class) == 0)
      installTenantInformation();
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=35", Integer.class) == 0)
      installRuntimeConnections();
    else if (db.queryForObject("select count(*) from summer_platform_directory_install where id=36", Integer.class) == 0)
      installAgentRuntimeMenu(false);
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=37", Integer.class) == 0)
      installAgentExecution();
    // Later menu installations derive their permissions from the active detail resource.
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=45", Integer.class) == 0) {
      migrateExecutionDetailBindings();
      db.update("insert into summer_platform_directory_install values (45)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=38", Integer.class) == 0) {
      resources.scan();
      String path = "/api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}/turns/{runId}/attachments";
      String resource = enterpriseEndpoint("com.abluepoint.summer.sample.development.AgentExecutionController", "POST", path);
      String submit = enterpriseEndpoint("com.abluepoint.summer.sample.development.AgentExecutionController", "POST",
          path.substring(0, path.lastIndexOf('/')));
      copyBindings("INTERFACE", submit, resource);
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
      db.update("insert into summer_platform_directory_install values (38)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=39", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String chat = "/api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", chat),
          enterpriseEndpoint(controller, "POST", chat + "/turns/{runId}/suggestion"));
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
      db.update("insert into summer_platform_directory_install values (39)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=40", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.runtimeconnection.RuntimeConnectionController";
      String path = "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "PATCH", path),
          enterpriseEndpoint(controller, "DELETE", path));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (40)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=41", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String path = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", path),
          enterpriseEndpoint(controller, "GET", path + "/concurrency"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (41)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=42", Integer.class) == 0) {
      // The session document endpoint installed by this step has been removed.
      db.update("insert into summer_platform_directory_install values (42)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=43", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String path = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      String submit = enterpriseEndpoint(controller, "POST", path + "/{chatId}/turns/{runId}");
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", path),
          enterpriseEndpoint(controller, "GET", path + "/projects/folders"));
      for (String method : List.of("PUT", "DELETE"))
        copyBindings("INTERFACE", submit, enterpriseEndpoint(controller, method, path + "/projects/{projectId}"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (43)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=44", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String path = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", path),
          enterpriseEndpoint(controller, "GET", path + "/projects/codex"));
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", path + "/{chatId}"),
          enterpriseEndpoint(controller, "GET", path + "/projects/{projectId}/sessions/{chatId}"));
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "PUT", path + "/projects/{projectId}"),
          enterpriseEndpoint(controller, "PUT", path + "/projects/codex/{sourceId}"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (44)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=47", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String chat = "/api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", chat),
          enterpriseEndpoint(controller, "GET", chat + "/turns/{runId}/updates"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (47)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=48", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String chat = "/api/v1/enterprises/{enterpriseId}/agent-executions/{chatId}";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "POST", chat + "/turns/{runId}"),
          enterpriseEndpoint(controller, "POST", chat + "/branches/{branchRequestId}"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (48)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=53", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      for (String detail : List.of("/{chatId}", "/projects/{projectId}/sessions/{chatId}"))
        copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", base + detail),
            enterpriseEndpoint(controller, "GET", base + detail + "/turns/{runId}/images/{imageId}"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (53)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=57", Integer.class) == 0) {
      resources.scan();
      String execution = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String files = "com.abluepoint.summer.sample.development.AgentProjectFilesController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions/projects/";
      String browse = enterpriseEndpoint(execution, "GET", base + "folders");
      for (String suffix : List.of("", "/mapping", "/preview", "/read"))
        copyBindings("INTERFACE", browse, enterpriseEndpoint(files, "GET", base + "{projectId}/files" + suffix));
      copyBindings("INTERFACE", enterpriseEndpoint(execution, "PUT", base + "{projectId}"),
          enterpriseEndpoint(files, "POST", base + "{projectId}/files"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (57)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=58", Integer.class) == 0) {
      resources.scan();
      String pkg = "com.abluepoint.summer.sample.runtimeconnection.";
      String path = "/api/v1/enterprises/{enterpriseId}/runtime-connections/{runtimeId}";
      String edit = enterpriseEndpoint(pkg + "RuntimeConnectionController", "PATCH", path);
      for (String method : List.of("GET", "PUT"))
        copyBindings("INTERFACE", edit, enterpriseEndpoint(pkg + "RuntimeAccessController", method, path + "/access"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (58)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=61", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      String project = base + "/projects/{projectId}";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "PUT", project),
          enterpriseEndpoint(controller, "PUT", project + "/pin"));
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", base),
          enterpriseEndpoint(controller, "PUT", base + "/{chatId}/read-state"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (61)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=62", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      for (String detail : List.of("/{chatId}", "/projects/{projectId}/sessions/{chatId}")) {
        String turn = base + detail + "/turns/{runId}";
        copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", turn + "/images/{imageId}"),
            enterpriseEndpoint(controller, "GET", turn + "/files/{fileId}"));
      }
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (62)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=63", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", base),
          enterpriseEndpoint(controller, "GET", base + "/runtimes/{runtimeId}/models"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (63)");
    }
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=65", Integer.class) == 0) {
      resources.scan();
      String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
      String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
      copyBindings("INTERFACE", enterpriseEndpoint(controller, "GET", base),
          enterpriseEndpoint(controller, "GET", base + "/rate-limits"));
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      db.update("insert into summer_platform_directory_install values (65)");
    }
  }

  private void migrateExecutionDetailBindings() {
    resources.scan();
    String controller = "com.abluepoint.summer.sample.development.AgentExecutionController";
    String base = "/api/v1/enterprises/{enterpriseId}/agent-executions";
    // stepsTurnId added one UUID immediately before Authentication. Check both signatures
    // so only the preceding incarnation of the same detail operation can supply grants.
    var replacements = db.queryForList("""
        select prior.resource_id as old_id, current_handler.resource_id as new_id
        from summer_interface_resource current_handler
        join summer_interface_resource prior on prior.locator_hash=current_handler.locator_hash
          and prior.generation=current_handler.generation-1 and prior.active=false
          and prior.configurable=true and prior.domain_kind=current_handler.domain_kind
        where current_handler.active=true and current_handler.configurable=true
          and current_handler.application_id='application' and current_handler.source='MVC'
          and current_handler.domain_kind='TENANT' and current_handler.http_method in ('GET','HEAD')
          and prior.handler_provenance like concat(?,'@agentExecutionController#%')
          and ((current_handler.normalized_path=? and prior.handler_provenance like
                '%.detail(java.lang.String,java.util.UUID,org.springframework.security.core.Authentication)')
            or (current_handler.normalized_path=? and prior.handler_provenance like
                '%.codexSession(java.lang.String,java.util.UUID,java.util.UUID,org.springframework.security.core.Authentication)'))
          and current_handler.handler_provenance=replace(prior.handler_provenance,
            ',org.springframework.security.core.Authentication)',',java.util.UUID,org.springframework.security.core.Authentication)')
        """, controller, base + "/{chatId}", base + "/projects/{projectId}/sessions/{chatId}");
    for (var row : replacements)
      copyBindings("INTERFACE", row.get("old_id").toString(), row.get("new_id").toString());
    if (!replacements.isEmpty())
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installApplicationConnectionMenu() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=13", Integer.class) > 0) return;
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published() && db.update("""
        update summer_menu_manifest_item set title_key='应用接入'
        where menu_id='oauth-clients' and title_key='OAuth 客户端' and manifest_version=?
        """, state.manifestVersion()) > 0) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      publication.published(next);
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    }
    db.update("insert into summer_platform_directory_install values (13)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installApplicationProfilePermissions() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=14", Integer.class) > 0) return;
    resources.scan();
    var create = applicationInterface("POST", "/api/security/applications");
    var edit = applicationInterface("PATCH", "/api/security/applications/{applicationId}");
    if (create.isEmpty() && edit.isEmpty()) return;
    int bound = copyApplicationPermissions("POST", "/api/security/oauth-clients", create.getFirst());
    bound += copyApplicationPermissions("PATCH", "/api/security/oauth-clients/{clientId}", edit.getFirst());
    if (bound > 0)
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (14)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installApplicationManagementMenu() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=15", Integer.class) > 0) return;
    var directory = ManagementConsumerMenus.APPLICATION_DIRECTORY;
    var page = ManagementConsumerMenus.APPLICATION_MANAGEMENT;
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      var items = db.queryForList("""
          select coalesce(l.sort_order,m.sort_order) as sort_order,m.client_code
          from summer_menu_manifest_item m left join summer_menu_domain_layout l
            on l.domain_key=? and l.menu_id=m.menu_id
          where m.menu_id=? and m.manifest_version=?
          """, PLATFORM.key(), page.id(), state.manifestVersion());
      if (!items.isEmpty()) {
        var item = items.getFirst();
        long next = state.manifestVersion() + 1;
        db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
        menu(directory.id(), null, directory.title(), ((Number) item.get("sort_order")).intValue(), next);
        db.update("""
            update summer_menu_manifest_item set parent_menu_id=null, client_code=? where menu_id=?
            """, item.get("client_code"), directory.id());
        db.update("""
            update summer_menu_manifest_item set parent_menu_id=?,title_key=?,sort_order=0 where menu_id=?
            """, directory.id(), page.title(), page.id());
        db.update("""
            update summer_menu_domain_layout set parent_menu_id=null,sort_order=null,version=version+1
            where domain_key=? and menu_id in (?,?) and (parent_menu_id is not null or sort_order is not null)
            """, PLATFORM.key(), directory.id(), page.id());
        publication.published(next);
        db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
      }
    }
    db.update("insert into summer_platform_directory_install values (15)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void renameApplicationManagementMenus() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=29", Integer.class) > 0) return;
    var directory = ManagementConsumerMenus.APPLICATION_DIRECTORY;
    var page = ManagementConsumerMenus.APPLICATION_MANAGEMENT;
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published() && db.update("""
        update summer_menu_manifest_item set title_key=case when menu_id=? then ? else ? end
        where manifest_version=? and ((menu_id=? and title_key in ('应用接入','应用接入管理'))
          or (menu_id=? and parent_menu_id=? and title_key in ('应用管理','应用接入管理')))
        """, directory.id(), directory.title(), page.title(), state.manifestVersion(),
        directory.id(), page.id(), directory.id()) > 0) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      publication.published(next);
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    }
    db.update("insert into summer_platform_directory_install values (29)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installApplicationDeletionPermission() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=16", Integer.class) > 0) return;
    resources.scan();
    var endpoints = applicationInterface("DELETE", "/api/security/applications/{applicationId}");
    if (endpoints.isEmpty()) return;
    String group = ManagementConsumerMenus.APPLICATION_DIRECTORY.id();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)",
        PLATFORM.key(), group, ManagementConsumerMenus.APPLICATION_DIRECTORY.title());
    addPermission(group, "delete", "删除应用", "INTERFACE", administratorRole());
    associations.bind(PLATFORM, group + "-delete", new Resource(endpoints.getFirst(), "INTERFACE", "MVC"));
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (16)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installApplicationSettingsPermissions() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=17", Integer.class) > 0) return;
    resources.scan();
    String app = "/api/security/applications/{applicationId}";
    var profile = applicationInterface("GET", "/api/v1/enterprises/{enterpriseId}/application-profile", "TENANT");
    if (profile.isEmpty()) return;
    int bound = 0;
    for (String setting : List.of("/security", "/permissions")) {
      bound += copyApplicationPermissions("GET", "/api/security/oauth-clients", applicationInterface("GET", app + setting).getFirst());
      bound += copyApplicationPermissions("PATCH", "/api/security/oauth-clients/{clientId}", applicationInterface("PUT", app + setting).getFirst());
    }
    for (String credential : List.of("/credentials", "/credentials/rotate")) {
      bound += copyApplicationPermissions("PATCH", "/api/security/oauth-clients/{clientId}", applicationInterface("POST", app + credential).getFirst());
    }
    String group = "application-api";
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "应用接口");
    addPermission(group, "profile", "读取企业应用资料", "INTERFACE", null);
    associations.bind(PLATFORM, group + "-profile", new Resource(profile.getFirst(), "INTERFACE", "MVC"));
    if (bound > 0) db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (17)");
  }

  private List<String> applicationInterface(String method, String path) {
    return applicationInterface(method, path, "PLATFORM");
  }

  private List<String> applicationInterface(String method, String path, String domain) {
    return db.queryForList("""
        select resource_id from summer_interface_resource where active=true and configurable=true
        and source='MVC' and domain_kind=? and http_method=? and normalized_path=?
        and handler_provenance like 'com.abluepoint.summer.sample.authorization.OAuthClientManagementController@%'
        """, String.class, domain, method, path);
  }

  private int copyApplicationPermissions(String method, String sourcePath, String target) {
    var source = applicationInterface(method, sourcePath);
    var permissionIds = db.queryForList("""
        select permission_id from summer_permission_resource
        where domain_key=? and resource_type='INTERFACE' and resource_id=?
        """, String.class, PLATFORM.key(), source.getFirst());
    for (String permissionId : permissionIds)
      associations.bind(PLATFORM, permissionId, new Resource(target, "INTERFACE", "MVC"));
    return permissionIds.size();
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installFamilyManagement() {
    if (!lockManagedPlatform()) return;
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=59", Integer.class) == 0)
      installFamilyTenant();
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=60", Integer.class) == 0)
      installPlatformFamilies();
  }

  private void installPlatformFamilies() {
    // Split only the shipped information menu from the tenant read operation. Retain
    // any custom permission bindings and never recreate a removed navigation grant.
    String info = ManagementConsumerMenus.FAMILY_INFORMATION.id();
    var bound = db.queryForList("""
        select permission_id from summer_permission_resource
        where domain_key=? and resource_type='MENU' and resource_id=?
        """, String.class, PLATFORM.key(), info);
    if (bound.equals(List.of("family-management-view"))) {
      db.update("""
          delete from summer_permission_resource where domain_key=? and permission_id='family-management-view'
          and resource_type='MENU' and resource_id=?
          """, PLATFORM.key(), info);
      installPersonalMenu(ManagementConsumerMenus.FAMILY_DIRECTORY, ManagementConsumerMenus.FAMILY_INFORMATION, "访问家庭信息");
    }
    var folder = ManagementConsumerMenus.FAMILY_PERMISSIONS;
    var platform = ManagementConsumerMenus.PLATFORM_DIRECTORY;
    db.update("""
        insert into summer_permission_group values (?,?,null,?,0,1) on duplicate key update version=version
        """, PLATFORM.key(), platform.id(), platform.title());
    db.update("insert into summer_permission_group values (?,?,?,?,80,1)",
        PLATFORM.key(), folder.id(), platform.id(), folder.title());
    for (var page : ManagementConsumerMenus.PLATFORM_FAMILY_PAGES) {
      if (page.equals(folder)) continue;
      String group = page.id().substring("platform/".length());
      String controller = page.equals(ManagementConsumerMenus.PLATFORM_FAMILIES) ? "PlatformFamilyController"
          : page.equals(ManagementConsumerMenus.FAMILY_ROLES) ? "FamilyRoleController" : "FamilyUserGroupController";
      int sort = ManagementConsumerMenus.defaultOrder(page);
      installPlatformPage(group, page.title(), controller, sort);
      db.update("update summer_permission_group set parent_group_id=?,sort_order=? where domain_key=? and group_id=?",
          ManagementConsumerMenus.platformParent(page.id()), sort, PLATFORM.key(), group);
    }
    db.update("insert into summer_platform_directory_install values (60)");
  }

  private void installFamilyTenant() {
    resources.scan();
    var folder = ManagementConsumerMenus.FAMILY_DIRECTORY;
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), folder.id(), folder.title());
    String path = "/api/v1/tenants/{tenantId}/family";
    String owner = "com.abluepoint.summer.sample.authorization.api.permission.FamilyController";
    for (var entry : java.util.Map.of("view", "查看家庭", "self", "管理本人家庭身份",
        "manage", "维护家庭资料及成员", "owner", "管理家庭所有权及管理员").entrySet()) {
      String operation = entry.getKey();
      addPermission(folder.id(), operation, entry.getValue(), "BUSINESS", null);
      boolean read = operation.equals("view");
      String id = enterpriseEndpoint(owner, read ? "GET" : "POST", read ? path : path + "/" + operation);
      associations.bind(PLATFORM, folder.id() + "-" + operation, new Resource(id, "INTERFACE", "MVC"));
    }
    for (var page : ManagementConsumerMenus.FAMILY_PAGES)
      associations.bind(PLATFORM, "family-management-view", new Resource(page.id(), "MENU", "MANAGEMENT"));
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      for (var page : ManagementConsumerMenus.FAMILY_PAGES)
        menu(page.id(), page.equals(folder) ? null : folder.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (59)");
  }

  private void installTenantInformation() {
    resources.scan();
    var page = ManagementConsumerMenus.TENANT_INFORMATION;
    String group = "tenant-information";
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "本企业信息");
    addPermission(group, "view", "查看本企业信息", "BUSINESS", null);
    addPermission(group, "edit", "编辑本企业信息", "BUSINESS", null);
    String owner = "com.abluepoint.summer.sample.authorization.api.permission.TenantInformationController";
    String path = "/api/v1/enterprises/{enterpriseId}/information";
    associations.bind(PLATFORM, "tenant-information-view", new Resource(page.id(), "MENU", "MANAGEMENT"));
    for (String readPath : List.of(path, path + "/areas"))
      associations.bind(PLATFORM, "tenant-information-view", new Resource(enterpriseEndpoint(owner, "GET", readPath), "INTERFACE", "MVC"));
    associations.bind(PLATFORM, "tenant-information-edit", new Resource(enterpriseEndpoint(owner, "PUT", path), "INTERFACE", "MVC"));

    for (var admin : db.queryForList("""
        select d.domain_key,r.role_id from summer_authorization_role r
        join summer_permission_role p on p.role_id=r.role_id and p.domain_key=concat('TENANT:',r.tenant_id)
        join summer_authorization_domain d on d.domain_key=p.domain_key and d.engine_mode='MANAGED'
        where r.built_in=true and r.code='TENANT:permission-administrator'
        """)) {
      String role = admin.get("role_id").toString();
      grantTenantInformation(db, admin.get("domain_key").toString(), role);
      db.update("update summer_authorization_role set version=version+1 where role_id=?", role);
    }
    db.update("""
        update summer_permission set name='成员管理导航',version=version+1 where domain_key like 'TENANT:%'
        and code='management-navigation-enterprise/users' and name='企业用户管理导航'
        """);
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      var folder = ManagementConsumerMenus.ENTERPRISE_DIRECTORY;
      menu(folder.id(), null, folder.title(), 20, next);
      menu(page.id(), folder.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
      db.update("update summer_menu_manifest_item set title_key=? where menu_id=? and title_key=?",
          ManagementConsumerMenus.ENTERPRISE_USERS.title(), ManagementConsumerMenus.ENTERPRISE_USERS.id(), "企业用户管理");
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (9)");
  }

  static void grantTenantInformation(JpaQueries db, String domainKey, String role) {
    db.update("""
        insert into summer_role_platform_permission(domain_key,role_id,permission_id,catalog_domain_key)
        select ?,?,permission_id,domain_key from summer_permission where domain_key='PLATFORM:platform'
        and permission_id in ('tenant-information-view','tenant-information-edit')
        """, domainKey, role);
  }

  private void installRuntimeConnections() {
    resources.scan();
    var page = ManagementConsumerMenus.RUNTIME_MANAGEMENT;
    String group = "tenant-agent-runtimes";
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "运行时连接");
    addPermission(group, "view", "查看运行时连接", "BUSINESS", null);
    addPermission(group, "manage", "管理运行时连接", "BUSINESS", null);
    associations.bind(PLATFORM, group + "-view", new Resource(page.id(), "MENU", "MANAGEMENT"));
    var endpoints = db.queryForList("""
        select resource_id,http_method from summer_interface_resource
        where active=true and configurable=true and domain_kind='TENANT'
        and application_id='application' and source='MVC' and handler_provenance like ?
        and http_method in ('GET','POST','PATCH')
        """, "com.abluepoint.summer.sample.runtimeconnection.RuntimeConnectionController@%");
    if (endpoints.size() != 4) throw new IllegalStateException("Missing runtime connection endpoint registrations");
    for (var endpoint : endpoints) {
      String permission = group + ("GET".equals(endpoint.get("http_method")) ? "-view" : "-manage");
      associations.bind(PLATFORM, permission, new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }
    db.update("""
        delete from summer_permission_resource
        where (domain_key=? and permission_id in ('tenant-agent-identities-view','tenant-agent-identities-manage'))
          or (resource_type='MENU' and resource_id='enterprise/agents')
        """, PLATFORM.key());
    db.update("""
        delete from summer_role_platform_permission
        where catalog_domain_key=? and permission_id in ('tenant-agent-identities-view','tenant-agent-identities-manage')
        """, PLATFORM.key());
    db.update("""
        update summer_permission set status='DISABLED',version=version+1
        where domain_key=? and permission_id in ('tenant-agent-identities-view','tenant-agent-identities-manage') and status='ACTIVE'
        """, PLATFORM.key());
    for (var admin : db.queryForList("""
        select d.domain_key,r.role_id from summer_authorization_role r
        join summer_permission_role p on p.role_id=r.role_id and p.domain_key=concat('TENANT:',r.tenant_id)
        join summer_authorization_domain d on d.domain_key=p.domain_key and d.engine_mode='MANAGED'
        where r.built_in=true and r.code='TENANT:permission-administrator'
        """)) {
      String role = admin.get("role_id").toString();
      grantRuntimeConnections(db, admin.get("domain_key").toString(), role);
      db.update("update summer_authorization_role set version=version+1 where role_id=?", role);
    }
    installAgentRuntimeMenu(true);
    db.update("delete from summer_menu_domain_layout where menu_id='enterprise/agents'");
    db.update("insert into summer_platform_directory_install values (35)");
  }

  private void installAgentRuntimeMenu(boolean newInstallation) {
    publication.lock(PLATFORM);
    var state = publication.read();
    var directory = ManagementConsumerMenus.AGENT_DIRECTORY;
    var page = ManagementConsumerMenus.RUNTIME_MANAGEMENT;
    long version = state.manifestVersion();
    if (state.published() && (newInstallation || db.queryForObject("""
        select count(*) from summer_menu_manifest_item where menu_id=? and manifest_version=?
        """, Integer.class, page.id(), version) == 1)) {
      int sortOrder = db.queryForObject("""
          select coalesce(max(l.sort_order),max(m.sort_order),0) from summer_menu_manifest_item m
          left join summer_menu_domain_layout l on l.menu_id=m.menu_id and l.domain_key=?
          where m.menu_id=? and m.manifest_version=?
          """, Integer.class, PLATFORM.key(), ManagementConsumerMenus.APPLICATION_DIRECTORY.id(), version);
      long next = version + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, version);
      if (newInstallation) {
        db.update("delete from summer_menu_manifest_item where menu_id='enterprise/agents'");
        menu(page.id(), directory.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
      }
      menu(directory.id(), null, directory.title(), sortOrder, next);
      db.update("""
          update summer_menu_manifest_item set parent_menu_id=?,title_key=?,sort_order=? where menu_id=? and manifest_version=?
          """, directory.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), page.id(), next);
      publication.published(next);
    }
    db.update("""
        update summer_menu_domain_layout set parent_menu_id=null,sort_order=null,version=version+1
        where domain_key=? and menu_id=? and (parent_menu_id is not null or sort_order is not null)
        """, PLATFORM.key(), page.id());
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (36)");
  }

  private void installAgentExecution() {
    resources.scan();
    var page = ManagementConsumerMenus.AGENT_EXECUTION;
    String group = "tenant-agent-execution";
    String permission = group + "-run";
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, page.title());
    addPermission(group, "run", "使用智能体和查看自己的会话", "BUSINESS", null);
    associations.bind(PLATFORM, permission, new Resource(page.id(), "MENU", "MANAGEMENT"));
    var endpoints = db.queryForList("""
        select resource_id from summer_interface_resource where active=true and configurable=true
        and domain_kind='TENANT' and application_id='application' and source='MVC'
        and http_method in ('GET','POST') and handler_provenance like ?
        and normalized_path not like '%/attachments' and normalized_path not like '%/suggestion'
        and normalized_path not like '%/runtimes/{runtimeId}/models'
        and normalized_path not like '%/rate-limits'
        and normalized_path not like '%/concurrency' and normalized_path not like '%/document' and normalized_path not like '%/updates'
        and normalized_path not like '%/projects/%' and normalized_path not like '%/branches/%'
        and normalized_path not like '%/images/%' and normalized_path not like '%/turns/%/files/%'
        """, String.class, "com.abluepoint.summer.sample.development.AgentExecutionController@%");
    if (endpoints.size() != 5) throw new IllegalStateException("Missing agent execution endpoints");
    for (String id : endpoints) associations.bind(PLATFORM, permission, new Resource(id, "INTERFACE", "MVC"));
    db.update("""
        insert into summer_role_platform_permission(domain_key,role_id,permission_id,catalog_domain_key)
        select p.domain_key,r.role_id,?,? from summer_authorization_role r join summer_permission_role p
        on p.role_id=r.role_id and p.domain_key=concat('TENANT:',r.tenant_id)
        join summer_authorization_domain d on d.domain_key=p.domain_key and d.engine_mode='MANAGED'
        where r.built_in=true and r.code='TENANT:permission-administrator'
        """, permission, PLATFORM.key());
    publication.lock(PLATFORM);
    var state = publication.read();
    var parent = ManagementConsumerMenus.AGENT_DIRECTORY;
    if (state.published() && db.queryForObject("""
        select count(*) from summer_menu_manifest_item where menu_id=? and manifest_version=?
        """, Integer.class, parent.id(), state.manifestVersion()) == 1) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      menu(page.id(), parent.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (37)");
  }

  static void grantRuntimeConnections(JpaQueries db, String domainKey, String role) {
    db.update("""
        insert into summer_role_platform_permission(domain_key,role_id,permission_id,catalog_domain_key)
        select ?,?,permission_id,domain_key from summer_permission where domain_key='PLATFORM:platform'
        and permission_id in ('tenant-agent-runtimes-view','tenant-agent-runtimes-manage','tenant-agent-execution-run')
        """, domainKey, role);
  }

  private void installEnterpriseMenus() {
    resources.scan();
    String root = "/api/v1/enterprises/{enterpriseId}";
    // Carry forward each installed operation's current permission bindings, including shared catalog permissions.
    // Binding roles and assigning users both require the old role-assignment qualification.
    for (var pair : List.of(
        List.of("GET", "/roles", "GET", "/user-groups"),
        List.of("POST", "/roles", "POST", "/user-groups"),
        List.of("PATCH", "/roles/{id}", "PUT", "/user-groups/{id}"),
        List.of("DELETE", "/roles/{id}", "DELETE", "/user-groups/{id}"),
        List.of("PUT", "/users/{username}/roles", "PUT", "/user-groups/{id}/roles"),
        List.of("GET", "/users/{username}/roles", "GET", "/members/{memberId}/user-groups"),
        List.of("PUT", "/users/{username}/roles", "PUT", "/members/{memberId}/user-groups"))) {
      String owner = pair.get(0).equals("DELETE") ? "PlatformRoleDeletionController" : "RolePermissionController";
      String oldResource = enterpriseEndpoint("com.abluepoint.summer.sample.authorization.api.permission." + owner, pair.get(0), root + pair.get(1));
      String newResource = enterpriseEndpoint("com.abluepoint.summer.sample.authorization.api.permission.EnterpriseUserGroupController", pair.get(2), root + pair.get(3));
      copyBindings("INTERFACE", oldResource, newResource);
    }
    String assignmentOwner = "com.abluepoint.summer.sample.organization.OrganizationController";
    copyBindings("INTERFACE", enterpriseEndpoint(assignmentOwner, "PUT", root + "/org-assignments:batch"),
        enterpriseEndpoint(assignmentOwner, "GET", root + "/members/{memberId}/org-assignments"));
    copyBindings("MENU", "organization", ManagementConsumerMenus.ENTERPRISE_USERS.id());
    copyBindings("MENU", "roles", ManagementConsumerMenus.ENTERPRISE_GROUPS.id());
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      var folder = ManagementConsumerMenus.ENTERPRISE_DIRECTORY;
      menu(folder.id(), null, folder.title(), 20, next);
      int sort = 20;
      for (var page : ManagementConsumerMenus.ENTERPRISE_PAGES) {
        menu(page.id(), folder.id(), page.title(), sort, next);
        db.update("update summer_menu_manifest_item set parent_menu_id=?,title_key=?,sort_order=? where menu_id=?",
            folder.id(), page.title(), sort, page.id());
        db.update("update summer_menu_domain_layout set parent_menu_id=null,sort_order=null,version=version+1 where domain_key=? and menu_id=?",
            PLATFORM.key(), page.id());
        sort += 10;
      }
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (7)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installSystemParameterPermissions() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=18", Integer.class) != 0) return;
    resources.scan();
    var endpoints = db.queryForList("""
        select resource_id,http_method,normalized_path from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like 'com.abluepoint.summer.sample.systemparameter.SystemParameter%'
        """);
    if (endpoints.isEmpty()) return;

    String group = "platform-system-parameters";
    String role = platformParameterRole(group);
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "平台系统参数");
    var operations = Map.of("view", "查询系统参数", "maintain", "维护系统参数",
        "publish", "发布系统参数", "rollback", "回滚系统参数",
        "events-view", "查询参数事件", "events-retry", "重试参数事件");
    operations.forEach((code, name) -> addPermission(group, code, name, "BUSINESS", role));
    addPermission(group, "menu", "系统参数导航", "MENU", role);
    addPermission(group, "data", "平台全部系统参数", "DATA", role);
    db.update("""
        insert into summer_permission_data_scope(domain_key,permission_id,data_resource_key,action,scope_preset)
        values(?,?,null,null,'TENANT_ALL')
        """, PLATFORM.key(), group + "-data");
    for (String operation : operations.keySet())
      db.update("""
          insert into summer_permission_data_interface(domain_key,permission_id,interface_permission_id)
          values(?,?,?)
          """, PLATFORM.key(), group + "-data", group + "-" + operation);

    for (var endpoint : endpoints) {
      String path = endpoint.get("normalized_path").toString();
      String method = endpoint.get("http_method").toString();
      boolean read = Set.of("GET", "HEAD").contains(method);
      String operation;
      if (path.contains("/system-parameter-events")) operation = read ? "events-view" : "events-retry";
      else if (read) operation = "view";
      else if (path.endsWith("/publish")) operation = "publish";
      else if (path.endsWith("/rollback")) operation = "rollback";
      else operation = "maintain";
      associations.bind(PLATFORM, group + "-" + operation,
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }
    associations.bind(PLATFORM, group + "-menu",
        new Resource(ManagementConsumerMenus.SYSTEM_PARAMETERS.id(), "MENU", "MANAGEMENT"));
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (18)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installRatholeConnections() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=20", Integer.class) != 0) return;
    resources.scan();
    var endpoints = db.queryForList("""
        select resource_id,http_method,normalized_path from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like 'com.abluepoint.summer.sample.connection.RatholeRoleConfigurationController@%'
        """);
    if (endpoints.isEmpty()) return;
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=19", Integer.class) == 0)
      installLegacyRatholePermissions();

    var servers = ManagementConsumerMenus.CONNECTION_SERVERS;
    var clients = ManagementConsumerMenus.CONNECTION_CLIENTS;
    installRatholeRole(servers, "网络连接服务端");
    installRatholeRole(clients, "网络连接客户端");
    ratholePermission(servers.id(), "review", "审核和撤销连接", "BUSINESS", "review");
    for (var endpoint : endpoints) {
      String path = endpoint.get("normalized_path").toString();
      String group = path.startsWith("/api/v1/platform/rathole-connections/servers") ? servers.id() : clients.id();
      String operation;
      if (Set.of("GET", "HEAD").contains(endpoint.get("http_method").toString())) operation = "view";
      else if (path.contains("/management")) operation = "management";
      else if (path.contains("/reviews/")) operation = "review";
      else operation = "forwarding";
      associations.bind(PLATFORM, group + "-" + operation,
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long version = state.manifestVersion();
      Integer dictionaryOrder = db.queryForObject("""
          select max(coalesce(l.sort_order,m.sort_order))
          from summer_menu_manifest_item m left join summer_menu_domain_layout l
            on l.domain_key=? and l.menu_id=m.menu_id
          where m.manifest_version=? and m.menu_id in ('dictionary','dictionary/manage','dictionary/groups','dictionary/divisions')
          """, Integer.class, PLATFORM.key(), version);
      String legacy = ManagementConsumerMenus.CONNECTION_MANAGEMENT.id();
      var directory = ManagementConsumerMenus.SYSTEM_MANAGEMENT;
      long next = version + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=? and menu_id<>?",
          next, version, legacy);
      menu(directory.id(), null, directory.title(),
          dictionaryOrder == null ? ManagementConsumerMenus.defaultOrder(directory) : dictionaryOrder + 1, next);
      var network = ManagementConsumerMenus.NETWORK_CONNECTIONS;
      menu(network.id(), directory.id(), network.title(), ManagementConsumerMenus.defaultOrder(network), next);
      for (var page : List.of(servers, clients)) {
        menu(page.id(), network.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
        db.update("""
            insert into summer_menu_domain_layout(layout_id,domain_key,menu_id,enabled,version)
            select ?,domain_key,?,false,1 from summer_menu_domain_layout
            where domain_key=? and menu_id=? and enabled=false
            """, PLATFORM.key() + ":" + page.id(), page.id(), PLATFORM.key(), legacy);
      }
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (20)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installMailAccounts() {
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList("select id from summer_platform_directory_install where id in (21,22,23,24,26,27)", Integer.class);
    if (installed.size() == 6) return;
    resources.scan();
    if (!installed.contains(21)) installMailAccountDirectory();
    if (!installed.contains(22))
      installMailAccountOperation(22, "POST", "/{id}/send-test", "send-test", "发送测试邮件");
    if (!installed.contains(23))
      installMailAccountOperation(23, "PUT", "/sender-settings", "sender-settings", "设置发件人名称");
    if (!installed.contains(24)) upgradeMailAccountOperations();
    if (!installed.contains(26))
      installSystemPage(ManagementConsumerMenus.MAIL_MANAGEMENT, ManagementConsumerMenus.MAIL_TEMPLATES, "邮件模板",
          "com.abluepoint.summer.sample.mail.MailTemplateController", 26, true);
    if (!installed.contains(27))
      installSystemPage(ManagementConsumerMenus.MAIL_MANAGEMENT, ManagementConsumerMenus.MAIL_SEND_RECORDS, "邮件发送记录",
          "com.abluepoint.summer.sample.mail.MailSendRecordController", 27, false);
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installLoginLogs() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=28", Integer.class) != 0) return;
    resources.scan();
    installSystemPage(ManagementConsumerMenus.LOG_MANAGEMENT, ManagementConsumerMenus.LOGIN_LOGS, "登录日志",
        "com.abluepoint.summer.sample.identity.LoginLogController", 28, false);
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installSystemSettings() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=30", Integer.class) != 0) return;
    resources.scan();
    installSystemPage(ManagementConsumerMenus.SYSTEM_MANAGEMENT, ManagementConsumerMenus.SYSTEM_SETTINGS, "系统设置",
        "com.abluepoint.summer.sample.systemsettings.SystemSettingsController", 30, true);
  }

  /** Keep the original enabled ancestor chain and role bindings when splitting navigation. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installNavigationAreas() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=64", Integer.class) != 0) return;
    var parent = ManagementConsumerMenus.SYSTEM_MANAGEMENT;
    var page = ManagementConsumerMenus.PAGE_SETTINGS;
    var agent = ManagementConsumerMenus.AGENT_EXECUTION;
    db.update("""
        insert into summer_permission_group values (?,?,null,'系统管理',0,1)
        on duplicate key update version=version
        """, PLATFORM.key(), parent.id());
    installPersonalMenu(parent, page, "访问页面设置");
    db.update("""
        update summer_permission_group set name=?,version=version+1
        where domain_key=? and group_id='tenant-agent-execution' and name='Agent 执行'
        """, agent.title(), PLATFORM.key());
    db.update("""
        update summer_permission set name='使用智能体和查看自己的会话',version=version+1
        where domain_key=? and permission_id='tenant-agent-execution-run' and name='执行 Agent 和查看自己的会话'
        """, PLATFORM.key());
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long version = state.manifestVersion();
      var current = db.queryForList(
          "select menu_id from summer_menu_manifest_item where manifest_version=?", String.class, version);
      // A retired directory or deliberately empty publication stays retired.
      boolean addPage = current.contains(parent.id()) && db.queryForObject(
          "select count(*) from summer_menu_manifest_item where menu_id=?", Integer.class, page.id()) == 0;
      if (addPage || current.contains(agent.id())) {
        long next = version + 1;
        db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, version);
        if (addPage) menu(page.id(), parent.id(), page.title(), ManagementConsumerMenus.defaultOrder(page), next);
        db.update("""
            update summer_menu_manifest_item set navigation_area=coalesce(navigation_area,'BUSINESS'),
              title_key=case when title_key='Agent 执行' then ? else title_key end,updated_at=CURRENT_TIMESTAMP
            where menu_id=? and manifest_version=?
            """, agent.title(), agent.id(), next);
        publication.published(next);
      }
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (64)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installMenuClients() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=66", Integer.class) != 0) return;
    installNavigationAreas();
    publication.lock(PLATFORM);
    MenuClientInstallation.upgrade(db, publication);
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (66)");
  }

  /** Regroup the two standard roots left by step 66, without restoring removed pages or grants. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installAgentNavigation() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=71", Integer.class) != 0) return;
    installMenuClients();
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published() && standardAgentRoots(state.manifestVersion())) {
      var directory = ManagementConsumerMenus.AGENT_DIRECTORY;
      var sessions = ManagementConsumerMenus.AGENT_EXECUTION;
      var runtime = ManagementConsumerMenus.RUNTIME_MANAGEMENT;
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next, state.manifestVersion());
      // The original directory may still have a row belonging to an earlier publication.
      menu(directory.id(), null, directory.title(), ManagementConsumerMenus.defaultOrder(directory), next);
      for (var page : List.of(directory, sessions, runtime)) {
        db.update("""
            update summer_menu_manifest_item set client_code='web-business',navigation_area='BUSINESS',
              menu_group_id=null,parent_menu_id=?,sort_order=?,
              title_key=case when menu_id='agent-management-directory' or
                (menu_id='agent-execution' and title_key in ('智能体','Agent 执行')) then ? else title_key end,
              updated_at=CURRENT_TIMESTAMP(6) where menu_id=? and manifest_version=?
            """, ManagementConsumerMenus.platformParent(page.id()), ManagementConsumerMenus.defaultOrder(page),
            page.title(), page.id(), next);
      }
      publication.published(next);
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    }
    db.update("insert into summer_platform_directory_install values (71)");
  }

  /** Promote only the standard scheduled-task page. No tenant role becomes a platform grant. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installScheduledTaskNavigation() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=72", Integer.class) != 0) return;
    installMenuClients();
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published() && db.update("""
        update summer_menu_manifest_item
        set title_key=?, sort_order=case when menu_group_id='platform' and parent_menu_id is null then sort_order else ? end,
            parent_menu_id=null, menu_group_id='platform',
            updated_at=CURRENT_TIMESTAMP(6)
        where menu_id='tasks' and path='/tasks' and client_code='web' and manifest_version=?
          and title_key in ('定时任务','任务管理','menu.tasks')
          and (parent_menu_id='platform-workspace' or
               (parent_menu_id is null and (menu_group_id is null or menu_group_id='platform')))
          and (title_key<>'定时任务' or parent_menu_id is not null or menu_group_id is null)
          and exists (select 1 from summer_menu_group where group_id='platform' and client_code='web')
        """, ManagementConsumerMenus.TASKS.title(), ManagementConsumerMenus.defaultOrder(ManagementConsumerMenus.TASKS),
            state.manifestVersion()) == 1) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next, state.manifestVersion());
      publication.published(next);
      db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    }
    db.update("insert into summer_platform_directory_install values (72)");
  }

  private boolean standardAgentRoots(long version) {
    return db.queryForObject("""
        select count(*) from summer_menu_manifest_item where manifest_version=? and parent_menu_id is null and (
          (menu_id='agent-execution' and client_code='web-business' and menu_group_id is null) or
          (menu_id='agent-management' and client_code='web' and (menu_group_id is null or menu_group_id='services')))
        """, Integer.class, version) == 2 && db.queryForObject("""
        select count(*) from summer_menu_manifest_item where menu_id='agent-management-directory'
          and (manifest_version=? or title_key<>'Agent 管理' or parent_menu_id is not null or icon_key not in ('','agent-management-directory'))
        """, Integer.class, version) == 0 && db.queryForObject("""
        select count(*) from summer_menu_domain_layout where domain_key=? and
          (menu_id='agent-management-directory' or
            (menu_id in ('agent-execution','agent-management') and (parent_menu_id is not null or sort_order is not null)))
        """, Integer.class, PLATFORM.key()) == 0 && db.queryForObject("""
        select count(*) from summer_permission_resource where resource_type='MENU' and resource_id='agent-management-directory'
        """, Integer.class) == 0;
  }

  /** Promote the retired workspace's default entry without enabling that workspace or its other children. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installPluginManagement() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=67", Integer.class) != 0) return;
    installMenuClients();
    resources.scan();
    var endpoints = db.queryForList("""
        select r.resource_id,r.http_method,r.normalized_path from summer_interface_resource r
        where r.active=true and r.configurable=true and r.domain_kind='PLATFORM'
          and r.application_id='application' and r.source='MVC'
          and r.handler_provenance like 'com.abluepoint.summer.sample.plugin.PluginController@%'
          and not exists (select 1 from summer_permission_resource b where b.domain_key=?
            and b.resource_type='INTERFACE' and b.resource_id=r.resource_id)
        """, PLATFORM.key());
    var page = ManagementConsumerMenus.PLUGINS;
    db.update("""
        insert into summer_permission_group values (?,?,null,?,102,1)
        on duplicate key update version=version
        """, PLATFORM.key(), page.id(), page.title());
    db.update("""
        update summer_permission_group set name=?,parent_group_id=null,sort_order=102,version=version+1
        where domain_key=? and group_id='plugins' and name='受信任插件'
          and parent_group_id='platform-workspace' and version=1
        """, page.title(), PLATFORM.key());
    db.update("""
        update summer_permission set name='插件管理导航',version=version+1
        where domain_key=? and permission_id='plugins-menu' and name='受信任插件导航' and version=1
        """, PLATFORM.key());

    String role = administratorRole();
    String base = "/api/v1/platform/plugins";
    var permissions = Map.of("view", "查看插件和操作记录", "maintain", "安装和启停插件", "uninstall", "卸载插件");
    for (var permission : permissions.entrySet()) {
      String suffix = permission.getKey();
      String id = page.id() + "-" + suffix;
      // Reserved identities and previously managed associations belong to the administrator.
      if (db.queryForObject("""
          select count(*) from summer_permission_identity where domain_key=? and (permission_id=? or code=?)
          """, Integer.class, PLATFORM.key(), id, id) != 0) continue;
      addPermission(page.id(), suffix, permission.getValue(), "BUSINESS", role);
      if ("view".equals(suffix) && db.queryForObject("""
          select count(*) from summer_permission_resource b join summer_permission p
            on b.domain_key=p.domain_key and b.permission_id=p.permission_id
          where b.domain_key=? and b.resource_type='MENU' and b.resource_id='plugins'
            and (b.permission_id<>'plugins-menu' or p.access_mode<>'AUTHORIZED' or p.status<>'ACTIVE')
          """, Integer.class, PLATFORM.key()) == 0)
        associations.bind(PLATFORM, id, new Resource(page.id(), "MENU", "MANAGEMENT"));
      for (var row : endpoints) {
        String method = row.get("http_method").toString();
        String path = row.get("normalized_path").toString();
        boolean matches = switch (suffix) {
          case "view" -> Set.of("GET", "HEAD").contains(method)
              && Set.of(base, base + "/{pluginId}/diagnostic", base + "/operations").contains(path);
          case "maintain" -> "POST".equals(method) && Set.of(base, base + "/{pluginId}:enable",
              base + "/{pluginId}:disable").contains(path);
          case "uninstall" -> "POST".equals(method) && (base + "/{pluginId}:uninstall").equals(path);
          default -> false;
        };
        if (matches) associations.bind(PLATFORM, id, new Resource(row.get("resource_id").toString(), "INTERFACE", "MVC"));
      }
    }
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long version = state.manifestVersion();
      boolean missing = db.queryForObject("select count(*) from summer_menu_manifest_item where menu_id='plugins'",
          Integer.class) == 0 && db.queryForObject("select count(*) from summer_menu_manifest_item where manifest_version=?",
          Integer.class, version) > 0;
      int moved = db.update("""
          update summer_menu_manifest_item set parent_menu_id=null,title_key=?,
            menu_group_id=(select group_id from summer_menu_group where group_id='platform' and client_code='web'),
            sort_order=case when sort_order=80 then 102 else sort_order end,updated_at=CURRENT_TIMESTAMP(6)
          where menu_id='plugins' and manifest_version=? and client_code='web'
            and parent_menu_id='platform-workspace' and title_key in ('受信任插件','menu.plugins')
            and not exists (select 1 from summer_menu_domain_layout where domain_key=? and menu_id='plugins'
              and parent_menu_id is not null)
          """, page.title(), version, PLATFORM.key());
      if (missing || moved > 0) {
        db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", version + 1, version);
        if (missing) menu(page.id(), null, page.title(), ManagementConsumerMenus.defaultOrder(page), version + 1);
        publication.published(version + 1);
      }
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (67)");
  }

  /** The upload step follows existing registration bindings once. Never recreate a removed grant. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installPluginUploads() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=68", Integer.class) != 0) return;
    installPluginManagement();
    resources.scan();
    var bindings = db.queryForList("""
        select p.permission_id, target.resource_id from summer_permission p
        join summer_permission_resource b on b.domain_key=p.domain_key and b.permission_id=p.permission_id
        join summer_interface_resource prior on prior.resource_id=b.resource_id
        join summer_interface_resource target on target.application_id=prior.application_id and target.source=prior.source
        where p.domain_key=? and p.access_mode='AUTHORIZED' and p.status='ACTIVE'
          and b.resource_type='INTERFACE' and prior.active=true and prior.configurable=true
          and prior.application_id='application' and prior.source='MVC' and prior.domain_kind='PLATFORM'
          and prior.http_method='POST' and prior.normalized_path='/api/v1/platform/plugins'
          and prior.handler_provenance like 'com.abluepoint.summer.sample.plugin.PluginController@%'
          and target.active=true and target.configurable=true and target.domain_kind='PLATFORM'
          and target.http_method='POST' and target.normalized_path='/api/v1/platform/plugins/package'
          and target.handler_provenance like 'com.abluepoint.summer.sample.plugin.PluginController@%'
          and not exists (select 1 from summer_permission_resource x where x.domain_key=p.domain_key
            and x.resource_type='INTERFACE' and x.resource_id=target.resource_id)
        """, PLATFORM.key());
    for (var binding : bindings)
      associations.bind(PLATFORM, binding.get("permission_id").toString(),
          new Resource(binding.get("resource_id").toString(), "INTERFACE", "MVC"));
    if (!bindings.isEmpty())
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (68)");
  }

  /** Keep the original plugins resource and URL. The new page has its own platform qualifications. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installPluginDataSources() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=69", Integer.class) != 0) return;
    installPluginUploads();
    resources.scan();
    var folder = ManagementConsumerMenus.PLUGIN_DIRECTORY;
    var list = ManagementConsumerMenus.PLUGIN_LIST;
    var sources = ManagementConsumerMenus.PLUGIN_SOURCES;
    var base = "/api/v1/platform/plugins/data-sources";
    var endpoints = db.queryForList("""
        select r.resource_id,r.http_method,r.normalized_path from summer_interface_resource r
        where r.active=true and r.configurable=true and r.domain_kind='PLATFORM'
          and r.application_id='application' and r.source='MVC' and r.normalized_path in (?,?)
          and r.handler_provenance like 'com.abluepoint.summer.sample.plugin.PluginController@%'
          and not exists (select 1 from summer_permission_resource b where b.domain_key=?
            and b.resource_type='INTERFACE' and b.resource_id=r.resource_id)
        """, base, base + ":check", PLATFORM.key());
    String role = administratorRole();
    for (String suffix : List.of("view", "maintain")) {
      String id = "plugins-sources-" + suffix;
      boolean view = "view".equals(suffix);
      if (db.queryForObject("""
          select count(*) from summer_permission_identity where domain_key=? and (permission_id=? or code=?)
          """, Integer.class, PLATFORM.key(), id, id) != 0) continue;
      boolean granted = role != null && db.queryForObject("""
          select count(*) from summer_role_permission g
          join summer_permission p on p.domain_key=g.domain_key and p.permission_id=g.permission_id
          join summer_permission_resource b on b.domain_key=p.domain_key and b.permission_id=p.permission_id
          join summer_interface_resource r on r.resource_id=b.resource_id
          where g.domain_key=? and g.role_id=? and g.permission_id=? and p.status='ACTIVE'
            and p.access_mode='AUTHORIZED' and b.resource_type='INTERFACE'
            and r.active=true and r.configurable=true and r.domain_kind='PLATFORM'
            and r.application_id='application' and r.source='MVC'
            and r.http_method=? and r.normalized_path='/api/v1/platform/plugins'
            and r.handler_provenance like 'com.abluepoint.summer.sample.plugin.PluginController@%'
          """, Integer.class, PLATFORM.key(), role, "plugins-" + suffix, view ? "GET" : "POST") == 1;
      addPermission("plugins", "sources-" + suffix, view ? "查看插件数据源" : "维护插件数据源",
          "BUSINESS", granted ? role : null);
      if (view) associations.bind(PLATFORM, id, new Resource(sources.id(), "MENU", "MANAGEMENT"));
      for (var row : endpoints) {
        var method = row.get("http_method").toString();
        boolean matches = base.equals(row.get("normalized_path"))
            ? (view ? Set.of("GET", "HEAD") : Set.of("PUT", "DELETE")).contains(method)
            : !view && "POST".equals(method);
        if (matches) associations.bind(PLATFORM, id, new Resource(row.get("resource_id").toString(), "INTERFACE", "MVC"));
      }
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    long version = state.manifestVersion();
    // Do not revive a deleted menu, overwrite a reserved ID or move a custom layout override.
    if (state.published() && db.queryForObject("""
        select count(*) from summer_menu_manifest_item where menu_id='plugins' and manifest_version=?
        """, Integer.class, version) == 1 && db.queryForObject("""
        select count(*) from summer_menu_manifest_item where menu_id in ('plugin-management','plugin-data-sources')
        """, Integer.class) == 0) {
      long next = version + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, version);
      menu(folder.id(), null, folder.title(), ManagementConsumerMenus.defaultOrder(folder), next);
      menu(sources.id(), folder.id(), sources.title(), ManagementConsumerMenus.defaultOrder(sources), next);
      var existing = db.queryForMap("""
          select parent_menu_id,menu_group_id,sort_order,client_code from summer_menu_manifest_item where menu_id='plugins'
          """);
      if ("web".equals(existing.get("client_code")) && db.queryForObject("""
          select count(*) from summer_menu_domain_layout where domain_key=? and menu_id='plugins'
          and parent_menu_id is not null
          """, Integer.class, PLATFORM.key()) == 0) {
        db.update("""
            update summer_menu_manifest_item set parent_menu_id=?,menu_group_id=?,sort_order=?,icon_key='plugin-management'
             where menu_id='plugin-management'
            """, existing.get("parent_menu_id"), existing.get("menu_group_id"), existing.get("sort_order"));
        db.update("""
            update summer_menu_manifest_item set parent_menu_id='plugin-management',menu_group_id=null,sort_order=?,
            title_key=case when title_key in ('插件管理','menu.plugins','受信任插件') then ? else title_key end,
            updated_at=CURRENT_TIMESTAMP(6) where menu_id='plugins'
            """, ManagementConsumerMenus.defaultOrder(list), list.title());
      }
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (69)");
  }

  /** Retire withdrawn handlers without replacing resource identities, role grants or custom labels. */
  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void retirePluginVersionSwitching() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=70", Integer.class) != 0) return;
    installPluginDataSources();
    resources.scan();
    int changed = db.update("""
        update summer_permission set name='安装和启停插件',version=version+1
        where domain_key=? and permission_id='plugins-maintain' and code='plugins-maintain'
          and name='安装、启停和切换插件版本' and version=1
        """, PLATFORM.key());
    if (changed != 0)
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (70)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installInterfaceLogActions() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=52", Integer.class) > 0) return;
    resources.scan();
    // Initialize the previous display values once. Edits belong to this resource generation.
    db.update("""
        update summer_interface_resource set log_action = case
          when http_method='POST' then 'SYSTEM_MESSAGE_SEND'
          when normalized_path='/api/v1/platform/system-messages/{id}' then 'SYSTEM_MESSAGE_DELETE'
          else 'SYSTEM_MESSAGE_DELETE_ALL' end
        where active=true and source='MVC' and application_id='application' and log_action is null
          and handler_provenance like 'com.abluepoint.summer.sample.identity.SystemMessageAdminController@%'
          and ((http_method in ('POST','DELETE') and normalized_path='/api/v1/platform/system-messages')
            or (http_method='DELETE' and normalized_path='/api/v1/platform/system-messages/{id}'))
        """);
    // Only upgrade management-write if it still owns catalog maintenance. Never restore a revoked grant.
    var bindings = db.queryForList("""
        select p.permission_id, target.resource_id from summer_permission p
        join summer_permission_resource b on b.domain_key=p.domain_key and b.permission_id=p.permission_id
        join summer_interface_resource prior on prior.resource_id=b.resource_id
        join summer_interface_resource target on target.application_id=prior.application_id and target.source=prior.source
        where p.domain_key=? and p.code='management-write' and p.access_mode='AUTHORIZED'
          and b.resource_type='INTERFACE' and prior.active=true and prior.configurable=true
          and prior.application_id='application' and prior.source='MVC' and prior.domain_kind='PLATFORM'
          and prior.http_method='POST' and prior.normalized_path='/api/v1/platform/interface-resources/refresh'
          and prior.handler_provenance like 'com.abluepoint.summer.sample.resource.InterfaceResourceCatalogController@%'
          and target.active=true and target.configurable=true and target.domain_kind='PLATFORM'
          and target.http_method='PUT' and target.normalized_path='/api/v1/platform/interface-resources/log-action'
          and target.handler_provenance like 'com.abluepoint.summer.sample.resource.InterfaceResourceCatalogController@%'
          and not exists (select 1 from summer_permission_resource x where x.domain_key=p.domain_key
            and x.resource_type='INTERFACE' and x.resource_id=target.resource_id)
        """, PLATFORM.key());
    for (var binding : bindings)
      associations.bind(PLATFORM, binding.get("permission_id").toString(),
          new Resource(binding.get("resource_id").toString(), "INTERFACE", "MVC"));
    if (!bindings.isEmpty())
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (52)");
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installMessageAdmin() {
    installSystemMessages();
    if (!lockManagedPlatform()) return;
    var installed = db.queryForList(
        "select id from summer_platform_directory_install where id in (50,51)", Integer.class);
    if (installed.contains(51)) return;
    resources.scan();
    String controller = "com.abluepoint.summer.sample.identity.SystemMessageAdminController";
    if (!installed.contains(50)) {
      installSystemPage(ManagementConsumerMenus.MESSAGE_DIRECTORY, ManagementConsumerMenus.MESSAGE_ADMIN,
          "系统消息管理", controller, 50, true);
    } else {
      // Extend only the built-in maintenance permission if it still controls sending.
      String permission = ManagementConsumerMenus.MESSAGE_ADMIN.id() + "-maintain";
      var targets = db.queryForList("""
          select resource_id from summer_interface_resource
          where active=true and configurable=true and domain_kind='PLATFORM'
            and application_id='application' and source='MVC' and handler_provenance like ?
            and http_method='DELETE' and normalized_path in ('/api/v1/platform/system-messages',
              '/api/v1/platform/system-messages/{id}')
            and exists (select 1 from summer_permission_resource b
              join summer_permission p on p.domain_key=b.domain_key and p.permission_id=b.permission_id
              join summer_interface_resource s on s.resource_id=b.resource_id
              where b.domain_key=? and b.permission_id=? and b.resource_type='INTERFACE'
                and p.access_mode='AUTHORIZED' and s.active=true and s.configurable=true
                and s.domain_kind='PLATFORM' and s.application_id='application' and s.source='MVC'
                and s.handler_provenance like ? and s.http_method='POST'
                and s.normalized_path='/api/v1/platform/system-messages')
          """, String.class, controller + "@%", PLATFORM.key(), permission, controller + "@%");
      for (String target : targets)
        associations.bind(PLATFORM, permission, new Resource(target, "INTERFACE", "MVC"));
      if (!targets.isEmpty())
        db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    }
    db.update("insert into summer_platform_directory_install values (51)");
  }

  private void installSystemPage(ManagementConsumerMenus.Page parent, ManagementConsumerMenus.Page page,
      String title, String controller,
      int marker, boolean maintainable) {
    var endpoints = db.queryForList("""
        select resource_id,http_method from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like ?
        """, controller + "@%");
    if (endpoints.isEmpty()) return;

    String group = page.id();
    String role = administratorRole();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, title);
    addPermission(group, "menu", title + "导航", "MENU", role);
    addPermission(group, "view", "查看" + title, "BUSINESS", role);
    if (maintainable) addPermission(group, "maintain", "维护" + title, "BUSINESS", role);
    associations.bind(PLATFORM, group + "-menu", new Resource(group, "MENU", "MANAGEMENT"));
    for (var endpoint : endpoints) {
      boolean read = Set.of("GET", "HEAD").contains(endpoint.get("http_method").toString());
      if (!read && !maintainable) continue;
      associations.bind(PLATFORM, group + (read ? "-view" : "-maintain"),
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      var entries = ManagementConsumerMenus.platformParent(parent.id()) == null
          ? List.of(parent, page) : List.of(ManagementConsumerMenus.SYSTEM_MANAGEMENT, parent, page);
      for (var entry : entries) {
        menu(entry.id(), ManagementConsumerMenus.platformParent(entry.id()), entry.title(),
            ManagementConsumerMenus.defaultOrder(entry), next);
      }
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (?)", marker);
  }

  private void installMailAccountDirectory() {
    var endpoints = db.queryForList("""
        select resource_id,http_method from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like 'com.abluepoint.summer.sample.mail.MailAccountController@%'
          and normalized_path not in ('/api/v1/platform/mail-accounts/{id}/send-test',
                                      '/api/v1/platform/mail-accounts/sender-settings')
        """);
    if (endpoints.isEmpty()) return;

    var page = ManagementConsumerMenus.MAIL_ACCOUNTS;
    String group = page.id();
    String role = administratorRole();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "邮箱账号");
    addPermission(group, "menu", "邮箱账号导航", "MENU", role);
    addPermission(group, "view", "查看邮箱账号", "BUSINESS", role);
    addPermission(group, "maintain", "维护邮箱账号", "BUSINESS", role);
    associations.bind(PLATFORM, group + "-menu", new Resource(group, "MENU", "MANAGEMENT"));
    for (var endpoint : endpoints) {
      boolean read = Set.of("GET", "HEAD").contains(endpoint.get("http_method").toString());
      associations.bind(PLATFORM, group + (read ? "-view" : "-maintain"),
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }

    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?",
          next, state.manifestVersion());
      for (var entry : List.of(ManagementConsumerMenus.SYSTEM_MANAGEMENT, ManagementConsumerMenus.MAIL_MANAGEMENT, page)) {
        menu(entry.id(), ManagementConsumerMenus.platformParent(entry.id()), entry.title(),
            ManagementConsumerMenus.defaultOrder(entry), next);
      }
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (21)");
  }

  private void installMailAccountOperation(int marker, String method, String path, String suffix, String title) {
    var endpoints = mailAccountResources(method, path, false);
    if (endpoints.isEmpty()) return;
    String group = ManagementConsumerMenus.MAIL_ACCOUNTS.id();
    addPermission(group, suffix, title, "BUSINESS", administratorRole());
    for (String endpoint : endpoints)
      associations.bind(PLATFORM, group + "-" + suffix, new Resource(endpoint, "INTERFACE", "MVC"));
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (?)", marker);
  }

  private List<String> mailAccountResources(String method, String path, boolean includeInactive) {
    return db.queryForList("""
        select resource_id from summer_interface_resource
        where (active=true or ?=true) and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC' and http_method=?
          and normalized_path=?
          and handler_provenance like 'com.abluepoint.summer.sample.mail.MailAccountController@%'
        order by generation desc
        """, String.class, includeInactive, method, "/api/v1/platform/mail-accounts" + path);
  }

  private void upgradeMailAccountOperations() {
    var password = mailAccountResources("PUT", "/{id}/password", false);
    var delete = mailAccountResources("DELETE", "/{id}", false);
    if (password.isEmpty() || delete.isEmpty()) return;

    var edit = mailAccountResources("PUT", "/{id}", false);
    if (!edit.isEmpty()) copyMailAccountBindings(edit.getFirst(), password.getFirst());

    var retired = mailAccountResources("POST", "/batch-delete", true);
    if (!retired.isEmpty()) {
      copyMailAccountBindings(retired.getFirst(), delete.getFirst());
      for (String resource : retired)
        db.update("""
            delete from summer_permission_resource where domain_key=? and resource_type='INTERFACE' and resource_id=?
            """, PLATFORM.key(), resource);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (24)");
  }

  private void copyMailAccountBindings(String from, String to) {
    var permissions = db.queryForList("""
        select permission_id from summer_permission_resource
        where domain_key=? and resource_type='INTERFACE' and resource_id=?
        """, String.class, PLATFORM.key(), from);
    for (String permission : permissions)
      associations.bind(PLATFORM, permission, new Resource(to, "INTERFACE", "MVC"));
  }

  @EventListener(ApplicationReadyEvent.class)
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public void installRatholePairingAndForwarding() {
    if (!lockManagedPlatform() || db.queryForObject(
        "select count(*) from summer_platform_directory_install where id=31", Integer.class) != 0) return;
    resources.scan();
    if (db.queryForObject("select count(*) from summer_platform_directory_install where id=20", Integer.class) == 0)
      installRatholeConnections();
    var endpoints = db.queryForList("""
        select resource_id,http_method,normalized_path from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like 'com.abluepoint.summer.sample.connection.RatholeRoleConfigurationController@%'
        """);
    if (endpoints.isEmpty()) return;
    for (var endpoint : endpoints) {
      String method = endpoint.get("http_method").toString();
      String path = endpoint.get("normalized_path").toString();
      String group = path.startsWith("/api/v1/platform/rathole-connections/servers")
          ? ManagementConsumerMenus.CONNECTION_SERVERS.id() : ManagementConsumerMenus.CONNECTION_CLIENTS.id();
      String operation;
      if (path.contains("/management/password") || (method.equals("DELETE") && path.endsWith("/management"))) {
        operation = "management";
      } else if (path.contains("/forwards") || path.contains("/pairing")) {
        operation = Set.of("GET", "HEAD").contains(method) ? "view" : "forwarding";
      } else {
        continue;
      }
      associations.bind(PLATFORM, group + "-" + operation,
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
    db.update("insert into summer_platform_directory_install values (31)");
  }

  private void installRatholeRole(ManagementConsumerMenus.Page page, String name) {
    String group = page.id();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, name);
    ratholePermission(group, "menu", name + "导航", "MENU", "menu");
    ratholePermission(group, "view", "查看" + name, "BUSINESS", "view");
    ratholePermission(group, "management", "配置管理接口", "BUSINESS", "maintain");
    ratholePermission(group, "forwarding", "配置转发", "BUSINESS", "maintain");
    associations.bind(PLATFORM, group + "-menu", new Resource(group, "MENU", "MANAGEMENT"));
  }

  private void ratholePermission(String group, String suffix, String name, String type, String legacySuffix) {
    addPermission(group, suffix, name, type, null);
    db.update("""
        insert into summer_role_permission(domain_key,role_id,permission_id)
        select g.domain_key,g.role_id,? from summer_role_permission g
        join summer_permission p on p.domain_key=g.domain_key and p.permission_id=g.permission_id
        where g.domain_key=? and g.permission_id=? and p.status='ACTIVE'
        """, group + "-" + suffix, PLATFORM.key(), ManagementConsumerMenus.CONNECTION_MANAGEMENT.id() + "-" + legacySuffix);
  }

  private void installLegacyRatholePermissions() {
    var endpoints = db.queryForList("""
        select resource_id,http_method,normalized_path from summer_interface_resource
        where active=true and configurable=true and domain_kind='PLATFORM'
          and application_id='application' and source='MVC'
          and handler_provenance like 'com.abluepoint.summer.sample.connection.RatholeConnectionController@%'
        """);
    if (endpoints.isEmpty()) return;

    var page = ManagementConsumerMenus.CONNECTION_MANAGEMENT;
    String group = page.id();
    String role = administratorRole();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, "连接管理");
    addPermission(group, "menu", "连接管理导航", "MENU", role);
    addPermission(group, "view", "查看连接配置和申请", "BUSINESS", role);
    addPermission(group, "maintain", "维护连接配置", "BUSINESS", role);
    addPermission(group, "review", "审核和撤销连接", "BUSINESS", role);
    for (var endpoint : endpoints) {
      boolean read = Set.of("GET", "HEAD").contains(endpoint.get("http_method").toString());
      String operation = read ? "view" : endpoint.get("normalized_path").toString().endsWith("/review") ? "review" : "maintain";
      associations.bind(PLATFORM, group + "-" + operation,
          new Resource(endpoint.get("resource_id").toString(), "INTERFACE", "MVC"));
    }
    associations.bind(PLATFORM, group + "-menu", new Resource(page.id(), "MENU", "MANAGEMENT"));

    db.update("insert into summer_platform_directory_install values (19)");
  }

  private String platformParameterRole(String role) {
    // Only prior dedicated maintainers who already hold the platform administrator role carry
    // their assignment across domains. Enterprise permissions alone cannot qualify.
    String administrator = administratorRole();
    if (db.queryForObject("""
        select count(*) from summer_authorization_role
        where code='TENANT:local-system-parameter-create-admin'
        """, Integer.class) == 0) return administrator;
    db.update("""
        insert into summer_authorization_role(role_id,tenant_id,name,code,built_in,status,version,created_at,updated_at)
        values(?,?,?, ?,false,'ACTIVE',1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        """, role, PLATFORM.id(), "平台系统参数管理员", "PLATFORM:system-parameter-administrator");
    db.update("insert into summer_permission_role values (?,?)", PLATFORM.key(), role);
    db.update("""
        insert into summer_permission_user_role(domain_key,username,role_id)
        select distinct p.domain_key,p.username,?
        from summer_permission_user_role p
        join summer_permission_user_role old on old.username=p.username
        join summer_authorization_role r on r.role_id=old.role_id
        where p.domain_key=? and p.role_id=? and old.domain_key like 'TENANT:%'
          and r.code='TENANT:local-system-parameter-create-admin' and r.status='ACTIVE'
        """, role, PLATFORM.key(), administrator);
    return role;
  }

  private void installEnterpriseDirectoryOperations() {
    resources.scan();
    String pkg="com.abluepoint.summer.sample.";
    String root="/api/v1/enterprises/{enterpriseId}";
    for(var pair : List.of(
        List.of("member.MemberController", "GET", "/members", "member.EnterpriseRosterController", "GET", "/user-roster"),
        List.of("member.MemberController", "POST", "/members", "member.EnterpriseRosterController", "GET", "/user-roster/candidates"),
        List.of("member.MemberController", "POST", "/members", "member.EnterpriseRosterController", "POST", "/user-roster"),
        List.of("member.MemberController", "POST", "/members/{memberId}:leave", "member.EnterpriseRosterController", "DELETE", "/user-roster/{username}"),
        List.of("authorization.api.permission.EnterpriseUserGroupController", "PUT", "/members/{memberId}/user-groups", "authorization.api.permission.EnterpriseUserGroupController", "PUT", "/user-roster/user-groups/{id}"),
        List.of("organization.OrganizationController", "GET", "/org-tree", "organization.EnterpriseDepartmentController", "GET", "/departments"),
        List.of("organization.OrganizationController", "POST", "/org-units", "organization.EnterpriseDepartmentController", "POST", "/departments"),
        List.of("organization.OrganizationController", "PATCH", "/org-units/{unitId}", "organization.EnterpriseDepartmentController", "PUT", "/departments/{id}"),
        List.of("organization.OrganizationController", "DELETE", "/org-units/{unitId}", "organization.EnterpriseDepartmentController", "DELETE", "/departments/{id}"),
        List.of("organization.OrganizationController", "DELETE", "/org-units/{unitId}", "organization.EnterpriseDepartmentController", "GET", "/departments/{id}/deletion-impact"),
        List.of("organization.OrganizationController", "PUT", "/org-assignments:batch", "organization.EnterpriseDepartmentController", "PUT", "/departments/{id}/members/{username}"),
        List.of("organization.OrganizationController", "PUT", "/org-assignments:batch", "organization.EnterpriseDepartmentController", "GET", "/departments/candidates"))) {
      copyBindings("INTERFACE", enterpriseEndpoint(pkg+pair.get(0),pair.get(1),root+pair.get(2)),
          enterpriseEndpoint(pkg+pair.get(3),pair.get(4),root+pair.get(5)));
    }
    db.update("update summer_authorization_domain set revision=revision+1 where engine_mode='MANAGED'");
    db.update("insert into summer_platform_directory_install values (8)");
  }

  private String enterpriseEndpoint(String controller, String method, String path) {
    return db.queryForObject("""
        select resource_id from summer_interface_resource where active=true and configurable=true and domain_kind='TENANT'
        and application_id='application' and source='MVC' and http_method=? and normalized_path=? and handler_provenance like ?
        """, String.class, method, path, controller + "@%");
  }

  private void copyBindings(String type, String source, String target) {
    db.update("""
        insert into summer_permission_resource(domain_key,permission_id,resource_type,resource_id)
        select b.domain_key,b.permission_id,b.resource_type,? from summer_permission_resource b
        join summer_authorization_domain d on d.domain_key=b.domain_key and d.engine_mode='MANAGED'
        where b.resource_type=? and b.resource_id=? and not exists
        (select 1 from summer_permission_resource t where t.domain_key=b.domain_key and t.permission_id=b.permission_id
          and t.resource_type=b.resource_type and t.resource_id=?)
        """, target, type, source, target);
  }

  private void installPlatformPage(String group, String title, String controller, int sort) {
    String role = administratorRole();
    resources.scan();
    db.update("insert into summer_permission_group values (?,?,null,?,0,1)", PLATFORM.key(), group, title);
    addPermission(group, "view", "查看" + title, "INTERFACE", role);
    addPermission(group, "manage", "维护" + title, "INTERFACE", role);
    addPermission(group, "menu", title + "导航", "MENU", role);
    var endpoints = db.queryForList("""
        select http_method,resource_id from summer_interface_resource where active=true and configurable=true
        and domain_kind='PLATFORM' and application_id='application' and source='MVC' and handler_provenance like ?
        """, "com.abluepoint.summer.sample.authorization.api.permission." + controller + "@%");
    if (endpoints.isEmpty()) throw new IllegalStateException("Missing endpoints for " + controller);
    for (var row : endpoints) {
      String method = row.get("http_method").toString();
      if (method.equals("HEAD")) continue;
      associations.bind(PLATFORM, group + (method.equals("GET") ? "-view" : "-manage"),
          new Resource(row.get("resource_id").toString(), "INTERFACE", "MVC"));
    }
    String page = "platform/" + group;
    associations.bind(PLATFORM, group + "-menu", new Resource(page, "MENU", "MANAGEMENT"));
    publication.lock(PLATFORM);
    var state = publication.read();
    if (state.published()) {
      long next = state.manifestVersion() + 1;
      db.update("update summer_menu_manifest_item set manifest_version=? where manifest_version=?", next, state.manifestVersion());
      menu("platform-management", null, "平台管理", 0, next);
      String parent = ManagementConsumerMenus.platformParent(page);
      for (var directory : List.of(ManagementConsumerMenus.PERSONAL_DIRECTORY, ManagementConsumerMenus.FAMILY_PERMISSIONS))
        if (directory.id().equals(parent))
          menu(directory.id(), ManagementConsumerMenus.platformParent(parent), directory.title(),
              ManagementConsumerMenus.defaultOrder(directory), next);
      var fileDirectory = ManagementConsumerMenus.FILE_DIRECTORY;
      if (fileDirectory.id().equals(parent)) {
        // Siblings with equal sort order use menu ID as the tie-breaker.
        int platformOrder = db.queryForObject("""
            select coalesce(l.sort_order,m.sort_order) from summer_menu_manifest_item m
            left join summer_menu_domain_layout l on l.domain_key=? and l.menu_id=m.menu_id
            where m.menu_id='platform-management'
            """, Integer.class, PLATFORM.key());
        menu(fileDirectory.id(), null, fileDirectory.title(), platformOrder, next);
      }
      menu(page, parent, title, sort, next);
      publication.published(next);
    }
    db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
  }

  // Handler identities include generic return types. Transfer only existing bindings whose
  // immediately preceding handler differs solely by the storage API type rename.
  private void migrateFileStoreManagerBindings() {
    var bindings = db.queryForList("""
        select current_handler.resource_id, binding.permission_id
        from summer_interface_resource current_handler
        join summer_interface_resource prior on prior.locator_hash=current_handler.locator_hash
          and prior.generation=current_handler.generation-1 and prior.active=false
          and prior.configurable=true and prior.domain_kind=current_handler.domain_kind
        join summer_permission_resource binding on binding.resource_id=prior.resource_id
          and binding.resource_type='INTERFACE' and binding.domain_key=?
        where current_handler.active=true and current_handler.configurable=true
          and current_handler.source='MVC' and current_handler.application_id='application'
          and current_handler.domain_kind='PLATFORM'
          and current_handler.normalized_path='/api/v1/platform/file-repositories'
          and current_handler.http_method in ('GET','HEAD','POST')
          and current_handler.handler_provenance like 'com.abluepoint.summer.sample.authorization.api.permission.FileRepositoryController@fileRepositoryController#%'
          and prior.handler_provenance<>current_handler.handler_provenance
          and replace(prior.handler_provenance,'com.abluepoint.summer.sample.storage.FileManager$',
              'com.abluepoint.summer.sample.storage.FileStoreManager$')=current_handler.handler_provenance
        """, PLATFORM.key());
    for (var row : bindings)
      associations.bind(PLATFORM, row.get("permission_id").toString(),
          new Resource(row.get("resource_id").toString(), "INTERFACE", "MVC"));
    if (!bindings.isEmpty())
      db.update("update summer_authorization_domain set revision=revision+1 where domain_key=?", PLATFORM.key());
  }

  private void permission(String suffix, String name, String type, String role) {
    addPermission("platform-directory", suffix, name, type, role);
  }

  void addMenuPermission(String group, String name, Collection<String> menus) {
    addPermission(group, "menu", name, "BUSINESS", null);
    for (String menu : menus)
      associations.bind(PLATFORM, group + "-menu", new Resource(menu, "MENU", "MANIFEST"));
  }

  private void addPermission(String group, String suffix, String name, String type, String role) {
    String id = group + "-" + suffix;
    db.update(
        "insert into summer_permission_identity values(?,?,?,?)", PLATFORM.key(), id, id, type);
    db.update(
        "insert into summer_permission"
            + " values(?,?,?,?,null,?,'AUTHORIZED',?,'ACTIVE',1)",
        PLATFORM.key(),
        id,
        id,
        name,
        type, group);
    if (role != null)
      db.update("insert into summer_role_permission values(?,?,?)", PLATFORM.key(), role, id);
  }

  private void menu(String id, String parent, String title, int sort, long version) {
    String client = ManagementConsumerMenus.defaultClient(id);
    String group = parent == null ? ManagementConsumerMenus.defaultGroup(id) : null;
    db.update(
        """
        insert into summer_menu_manifest_item(menu_id,parent_menu_id,path,title_key,icon_key,sort_order,manifest_version,client_code,menu_group_id,created_at,updated_at)
        values(?,?,?,?,'',?,?,?,(select group_id from summer_menu_group where group_id=? and client_code=?),CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
        on duplicate key update manifest_version=values(manifest_version)
        """,
        id,
        parent,
        "/" + id,
        title,
        sort,
        version,
        client,
        group,
        client);
  }
}
