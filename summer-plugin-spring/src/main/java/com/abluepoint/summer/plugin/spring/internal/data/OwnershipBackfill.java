package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.spring.api.PluginSchema;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.*;
import java.sql.*;
import java.util.*;

/** Only the explicitly resolved pair for each tenant and primary key may be written. */
final class OwnershipBackfill {
    private OwnershipBackfill() {}
    record Result(long count, String proof) {}

    static Result check(Connection c, PluginTables tables, String pluginId, PluginDataResource resource,
                        Set<String> present, PluginSchema.Ownership owners, PreparedStatement update)
            throws SQLException {
        String owner = tables.column(resource.scope().owner());
        String department = tables.column(resource.scope().department());
        boolean hasOwner = present.contains(resource.scope().owner());
        boolean hasDepartment = present.contains(resource.scope().department());
        String tenant = tables.column("tenant_id");
        String id = tables.column(resource.primaryKey());
        String query = "SELECT " + tenant + "," + id + "," + (hasOwner ? owner : "NULL") + ","
                + (hasDepartment ? department : "NULL") + " FROM " + tables.table(resource.id())
                + (hasOwner && hasDepartment ? " WHERE " + owner + " IS NULL OR " + department + " IS NULL" : "")
                + " ORDER BY " + tenant + "," + id;
        long count = 0;
        boolean unresolved = false;
        try (var statement = c.createStatement(); var rows = statement.executeQuery(query)) {
            var sha = MessageDigest.getInstance("SHA-256");
            var proof = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha));
            while (rows.next()) {
                count++;
                if (rows.getString(3) != null || rows.getString(4) != null) {
                    unresolved = true;
                    continue;
                }
                var row = new PluginSchema.Row(pluginId, resource.id(), rows.getString(1), rows.getString(2));
                var assignment = owners.resolve(row);
                if (assignment == null) {
                    unresolved = true;
                    continue;
                }
                proof.writeUTF(row.tenant());
                proof.writeUTF(row.id());
                proof.writeUTF(assignment.owner());
                proof.writeUTF(assignment.department());
                if (update != null) {
                    update.setString(1, assignment.owner());
                    update.setString(2, assignment.department());
                    update.setString(3, row.tenant());
                    update.setObject(4, rows.getObject(2));
                    if (update.executeUpdate() != 1) throw new SQLException("Ownership row changed");
                }
            }
            return new Result(count, unresolved ? null : HexFormat.of().formatHex(sha.digest()));
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Cannot verify ownership assignments", error);
        }
    }

    static void apply(Connection c, PluginTables tables, String pluginId, PluginDataResource resource,
                      PluginSchema.Ownership owners, Result expected) throws SQLException {
        String owner = tables.column(resource.scope().owner());
        String department = tables.column(resource.scope().department());
        String sql = "UPDATE " + tables.table(resource.id()) + " SET " + owner + "=?, " + department
                + "=? WHERE " + tables.column("tenant_id") + "=? AND " + tables.column(resource.primaryKey())
                + "=? AND " + owner + " IS NULL AND " + department + " IS NULL";
        c.setAutoCommit(false);
        try (var update = c.prepareStatement(sql)) {
            var actual = check(c, tables, pluginId, resource, Set.of(resource.scope().owner(),
                    resource.scope().department()), owners, update);
            if (actual.proof() == null || !actual.equals(expected)) throw new SQLException("Ownership mapping changed");
            tables.verifyOwnership(c, resource);
            c.commit();
        } catch (SQLException | RuntimeException failure) {
            c.rollback();
            throw failure;
        }
        c.setAutoCommit(true);
    }
}
