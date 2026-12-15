package com.abluepoint.summer.sample.authorization.application.permission;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.sample.error.IdempotencyKey;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.authorization.application.permission.PermissionService.Result;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.util.Map;
import org.apache.commons.codec.digest.DigestUtils;
import tools.jackson.databind.ObjectMapper;

/** A receipt is read and recorded under the caller's authorization-domain lock. */
record PermissionMutation(JpaQueries db, ObjectMapper json, String domain, String actor,
                          String operation, String key, String fingerprint) {
  static void requireKey(String key) {
    IdempotencyKey.require(key);
    if (!key.matches("[A-Za-z0-9._:-]{1,128}")) throw IdempotencyKey.invalid();
  }

  static PermissionMutation request(JpaQueries db, ObjectMapper json, String domain, String actor,
                                    String operation, String key, Object canonicalRequest) {
    return new PermissionMutation(db, json, domain, actor, operation, key,
        DigestUtils.sha256Hex(json.writeValueAsString(canonicalRequest)));
  }

  Result replay(String conflict) {
    var receipts = db.queryForList("""
        select fingerprint,response_json,response_status,response_version
        from summer_permission_mutation where domain_key=? and actor=? and operation_key=? and idempotency_key=?
        """, domain, actor, operation, key);
    if (receipts.isEmpty()) return null;
    var receipt = receipts.getFirst();
    if (!fingerprint.equals(receipt.get("fingerprint")))
      throw SummerException.withMessage(CommonReturnCode.IDEMPOTENCY_CONFLICT, conflict);
    return new Result(json.readValue(receipt.get("response_json").toString(), Map.class),
        ((Number) receipt.get("response_status")).intValue(), ((Number) receipt.get("response_version")).longValue());
  }

  Result save(Result result) {
    db.update("""
        insert into summer_permission_mutation
        (domain_key,actor,operation_key,idempotency_key,fingerprint,response_json,response_status,response_version)
        values (?,?,?,?,?,?,?,?)
        """, domain, actor, operation, key, fingerprint, json.writeValueAsString(result.body()),
        result.status(), result.version());
    return result;
  }
}
