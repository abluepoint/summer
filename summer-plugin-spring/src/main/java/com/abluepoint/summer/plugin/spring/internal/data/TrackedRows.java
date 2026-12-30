package com.abluepoint.summer.plugin.spring.internal.data;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginDataResource;
import com.abluepoint.summer.plugin.api.PluginDetail;
import com.abluepoint.summer.plugin.api.PluginInvocation.Records;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.spring.api.PluginDatabase;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

public final class TrackedRows implements PluginRows {
    private record Result(Stamp stamp, Map<String,Object> projection) {}
    private final JdbcTemplate jdbc;
    private final PluginTables tables;
    private final PluginDetail detail;
    private final PluginDataResource resource;
    private final String operation;

    public TrackedRows(PluginDatabase database, PluginSnapshot snapshot, String operation, String detailId) {
        this.operation = operation;
        detail = Objects.requireNonNull(snapshot.details().get(detailId));
        jdbc = new JdbcTemplate(database.source());
        tables = jdbc.execute((ConnectionCallback<PluginTables>) connection -> {
            var verified = new PluginTables(connection,database.namespace(),snapshot);
            verified.verifyOwner(connection,snapshot);
            return verified;
        });
        resource = tables.resources.get(detail.resource());
        if (!resource.read().contains(operation) || resource.scope() == null)
            throw new SummerException(CommonReturnCode.FORBIDDEN);
    }

    @Override public Stamp stamp(String tenant, String id, Records range) {
        return read(tenant,id,range,List.of(resource.primaryKey(),detail.version())).stamp();
    }

    @Override public Map<String,Object> projection(String tenant, String id, Records range, Stamp expected) {
        if (!operation.equals(detail.id())) throw new SummerException(CommonReturnCode.FORBIDDEN);
        var result = read(tenant,id,range,detail.columns());
        if (!result.stamp().equals(expected)) throw new SummerException(CommonReturnCode.CONFLICT);
        return result.projection();
    }

    private Result read(String tenant, String id, Records range, List<String> columns) {
        if (tenant == null || tenant.isBlank() || id == null || range == null || range.empty())
            throw new SummerException(CommonReturnCode.FORBIDDEN);
        return jdbc.execute((ConnectionCallback<Result>) connection -> {
            var sql = PluginSql.row(tables,operation,resource,columns,range);
            try (var statement = connection.prepareStatement(sql.text())) {
                sql.bind(statement,tenant);
                statement.setString(sql.index(1),id);
                try (var rs = statement.executeQuery()) {
                    if (!rs.next() || !id.equals(rs.getString(columns.indexOf(resource.primaryKey())+1)))
                        throw new SummerException(CommonReturnCode.NOT_FOUND);
                    var stamp = new Stamp(rs.getString(columns.size()+1),rs.getLong(columns.size()+2),
                            rs.getLong(columns.indexOf(detail.version())+1));
                    var data = new LinkedHashMap<String,Object>();
                    for (int i=0;i<columns.size();i++) data.put(columns.get(i),rs.getObject(i+1));
                    return new Result(stamp,Collections.unmodifiableMap(data));
                }
            }
        });
    }
}
