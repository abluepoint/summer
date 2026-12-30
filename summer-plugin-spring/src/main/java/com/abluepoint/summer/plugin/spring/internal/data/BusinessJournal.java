package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginInvocation.Command;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spi.PluginRequest;
import com.abluepoint.summer.plugin.spi.PluginResult;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginJournal.Event;
import com.abluepoint.summer.plugin.spring.api.PluginJournal.Summary;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The receipt and the outbox entry are the same row, committed by the plugin's JDBC transaction. */
public final class BusinessJournal {
    record Result(Object response, boolean changed) {}
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate jdbc;
    private final String table;
    private final String plugin;
    private final TransactionTemplate writes;

    BusinessJournal(PluginDatabase db, PluginTables tables, String plugin, JdbcTransactionManager transactions) {
        jdbc = new JdbcTemplate(db.source());
        table = tables.table(PluginTables.JOURNAL);
        this.plugin = plugin;
        writes = new TransactionTemplate(transactions);
    }

    /** Diagnostics and delivery never initialize a namespace. */
    public static BusinessJournal open(PluginDatabase db, PluginSnapshot descriptor) {
        if (db == null || !descriptor.hasJournal()) throw new IllegalStateException("Plugin journal unavailable");
        try (var connection = db.source().getConnection()) {
            var tables = new PluginTables(connection, db.namespace(), descriptor);
            tables.verifyOwner(connection, descriptor);
            tables.verifyJournal(connection);
            return new BusinessJournal(db, tables, descriptor.pluginId(), new JdbcTransactionManager(db.source()));
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot verify plugin journal", failure);
        }
    }

    static String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    Object execute(String operation, PluginRequest request, Command command, String proof,
                   Supplier<Result> invoke, Runnable authorizeReplay) {
        String identity = digest(List.of(plugin, command.installId(), request.tenantId(), command.actor(), operation, command.key()));
        String fingerprint = digest(List.of(command.version(), command.revision(), new TreeMap<>(request.fields())));
        Result result = writes.execute(tx -> {
            try {
                jdbc.update("INSERT INTO " + table + " (receipt_id,fingerprint,scope_proof,event_id,plugin_id,install_id,"
                                + "plugin_version,plugin_revision,tenant_id,actor,operation_id,request_id,occurred_at,outcome,delivered)"
                                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'IN_PROGRESS',0)", identity, fingerprint, proof,
                        UUID.randomUUID().toString(), plugin, command.installId(), command.version(), command.revision(),
                        request.tenantId(), command.actor(), operation, request.requestId(), System.currentTimeMillis());
            } catch (DuplicateKeyException existing) {
                // End this transaction first: a duplicate aborts the transaction on PostgreSQL.
                tx.setRollbackOnly();
                return null;
            }
            Result response = Objects.requireNonNull(invoke.get());
            Object safe = PluginResult.copyJson(response.response());
            String body = JSON.writeValueAsString(safe);
            if (body.getBytes(StandardCharsets.UTF_8).length > 60 * 1024)
                throw new IllegalStateException("Plugin write response exceeds receipt limit");
            if (jdbc.update("UPDATE " + table + " SET outcome=?,response_json=? WHERE receipt_id=? AND outcome='IN_PROGRESS'",
                    response.changed() ? "SUCCESS" : "NO_CHANGE",body,identity) != 1)
                throw new IllegalStateException("Missing plugin receipt");
            return new Result(safe, response.changed());
        });
        if (result != null) return result.response();
        authorizeReplay.run();
        return jdbc.queryForObject("SELECT fingerprint,scope_proof,response_json FROM " + table
                        + " WHERE receipt_id=? AND outcome IN ('SUCCESS','NO_CHANGE')", (row, index) -> {
            if (!fingerprint.equals(row.getString(1))) throw new SummerException(CommonReturnCode.IDEMPOTENCY_CONFLICT);
            if (!proof.equals(row.getString(2))) throw new SummerException(CommonReturnCode.FORBIDDEN);
            return PluginResult.copyJson(JSON.readValue(row.getString(3), Object.class));
        }, identity);
    }

    public Summary summary(String installation) {
        return jdbc.queryForObject("SELECT COUNT(*), COALESCE(SUM(CASE WHEN delivered=0 THEN 1 ELSE 0 END),0) FROM "
                + table + " WHERE plugin_id=? AND install_id=? AND outcome IN ('SUCCESS','NO_CHANGE')",
                (rs, i) -> new Summary(rs.getLong(1), rs.getLong(2)), plugin, installation);
    }

    public void deliver(String installation, Consumer<Event> receiver) {
        var batch = jdbc.query("SELECT event_id,plugin_id,install_id,plugin_version,plugin_revision,operation_id,"
                        + "tenant_id,actor,request_id,outcome,occurred_at FROM " + table
                        + " WHERE plugin_id=? AND install_id=? AND delivered=0 AND outcome IN ('SUCCESS','NO_CHANGE')"
                        + " ORDER BY occurred_at,event_id LIMIT 100",
                (r,i) -> new Event(r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                        r.getLong(5),r.getString(6),r.getString(7),r.getString(8),r.getString(9),
                        r.getString(10), Instant.ofEpochMilli(r.getLong(11))), plugin, installation);
        for (var event : batch) {
            receiver.accept(event);
            jdbc.update("UPDATE " + table + " SET delivered=1 WHERE event_id=? AND delivered=0",event.eventId());
        }
    }
}
