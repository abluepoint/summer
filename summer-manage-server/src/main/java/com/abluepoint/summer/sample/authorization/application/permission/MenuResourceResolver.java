package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.domain.permission.PermissionReturnCode;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Domain;
import com.abluepoint.summer.security.authorization.ResourceAuthorization.Resource;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import org.springframework.stereotype.Service;

@Service
public class MenuResourceResolver implements TrustedPermissionResourceResolver {
  private final JpaQueries db;
  private final MenuPublicationState publication;

  public MenuResourceResolver(JpaQueries db, MenuPublicationState publication) {
    this.db = db;
    this.publication = publication;
  }

  public String type() {
    return "MENU";
  }

  public Resource resolve(Domain domain, String id) {
    // The caller holds the domain lock before taking the shared publication/catalog locks.
    publication.lock(domain);
    var rows =
        db.queryForList(
            "select menu_id from summer_menu_manifest_item where menu_id=? and"
                + " manifest_version=(select manifest_version from summer_menu_publication where"
                + " publication_id='global') for update",
            id);
    if (rows.isEmpty()
        && !(Boolean.FALSE.equals(
                db.queryForObject(
                    "select published from summer_menu_publication where publication_id='global'",
                    Boolean.class))
            && com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus.contains(id)))
      throw SummerException.withMessage(PermissionReturnCode.INVALID, "Unknown menu resource");
    return new Resource(
        id, "MENU", com.abluepoint.summer.sample.authorization.domain.permission.ManagementConsumerMenus.contains(id) ? "MANAGEMENT" : "MANIFEST");
  }
}
