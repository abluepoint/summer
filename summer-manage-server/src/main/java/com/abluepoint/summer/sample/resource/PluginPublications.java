package com.abluepoint.summer.sample.resource;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldSource;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions;
import com.abluepoint.summer.sample.persistence.JpaQueries;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Durable declarations feed both resource scans and the currently eligible node. */
@Component
public final class PluginPublications {
    public record Changed(String pluginId, PluginSnapshot previous, PluginSnapshot current, String requestId) {}
    public record NavigationChanged() {}
    public record Operation(String id, String method, String path, String consumes,
                            PathPattern pattern, Set<Field> fields, String handler, String dataAction) {}
    public record Entry(PluginRuntime.Revision revision, String installId, String publisher, String version, boolean enabled,
                        PluginSnapshot snapshot, Map<String, Operation> operations, Map<String, JsonNode> pages) {
        public String id() { return revision.pluginId(); }
        public String domain() { return snapshot.domain(); }
        public String menuId(String id) { return "plugins/" + id() + "/" + id; }

        public Map<String, Object> metadata(String pageId) {
            var page = snapshot.pages().get(pageId);
            var metadata = new LinkedHashMap<String, Object>();
            metadata.put("domain", domain());
            metadata.put("pluginId", id());
            metadata.put("pageId", pageId);
            metadata.put("installId", installId);
            metadata.put("revision", revision.revision());
            metadata.put("moduleDigest", page.moduleDigest());
            if (page.styleDigest() != null) metadata.put("styleDigest", page.styleDigest());
            var endpoints = new LinkedHashMap<String, Object>();
            var journaled = new HashSet<String>();
            for (var table : snapshot.dataResources()) if (table.scope() != null) journaled.addAll(table.write());
            var files = snapshot.fileGrants();
            for (var endpoint : pages.get(pageId).path("page").path("endpoints")) {
                var op = operations.get(endpoint.asString());
                var api = new LinkedHashMap<String,Object>();
                api.put("method",op.method());
                api.put("path",op.path());
                var file = files.get(op.id());
                if (file != null) api.put("fileAction",file.action().name());
                if (journaled.contains(op.id()) || file != null && file.action() ==
                        com.abluepoint.summer.plugin.api.PluginFileGrant.Action.UPLOAD) api.put("idempotent",true);
                endpoints.put(op.id(),api);
            }
            metadata.put("endpoints", endpoints);
            return metadata;
        }
    }

    private final JpaQueries db;
    private final JsonMapper json;
    private final ObjectProvider<PluginRuntime> runtime;
    private static final Set<String> STYLES = Set.of("pluginPage", "pluginSize", "pluginRecordId",
            "pluginName", "pluginVersion", "pluginOption", "requestTextStyle");

    public PluginPublications(JpaQueries db, JsonMapper json, ObjectProvider<PluginRuntime> runtime) {
        this.db = db;
        this.json = json;
        this.runtime = runtime;
    }

    public List<Entry> entries() {
        return db.queryForList("""
                select p.plugin_id,p.artifact_digest,p.install_id,p.version,p.revision,p.status,
                       r.publisher,r.snapshot_json
                from summer_plugin p left join summer_plugin_release r
                  on r.artifact_digest=p.artifact_digest and r.plugin_id=p.plugin_id and r.version=p.version
                where p.plugin_source='OSGI' and p.status<>'UNINSTALLED' order by p.plugin_id
                """).stream().map(row -> {
            var stored = json.readTree(Objects.requireNonNull((String)row.get("snapshot_json")));
            var snapshot = json.treeToValue(stored, PluginSnapshot.class);
            if (!snapshot.pluginId().equals(row.get("plugin_id"))) throw new IllegalStateException("Plugin release mismatch");
            var revision = new PluginRuntime.Revision(snapshot.pluginId(), (String)row.get("artifact_digest"),
                    ((Number)row.get("revision")).longValue());
            // Phase-one snapshots predate endpoint provenance and have never owned HTTP resources.
            // Keep the registration accessible for diagnostics and removal without publishing an obsolete handler.
            if (!snapshot.hasSupportedHandlers()) {
                return new Entry(revision, (String)row.get("install_id"), (String)row.get("publisher"),
                        (String) row.get("version"), false, snapshot, Map.of(), Map.of());
            }
            return compile(snapshot, revision, Objects.requireNonNull((String)row.get("install_id")),
                    (String)row.get("publisher"), (String) row.get("version"),
                    "ENABLED".equals(row.get("status")));
        }).toList();
    }

    public boolean ready(Entry entry) {
        if (!entry.enabled()) return false;
        try {
            var node = runtime.getIfAvailable();
            return node != null && node.ready(entry.revision());
        } catch (org.springframework.beans.BeansException unavailable) {
            return false;
        }
    }

    public PluginRuntime current(Entry expected) {
        var entry = entries().stream().filter(it -> it.id().equals(expected.id())).findFirst().orElseThrow(
                () -> new AccessDeniedException("Plugin unavailable"));
        if (!entry.revision().equals(expected.revision()) || !entry.installId().equals(expected.installId()) || !ready(entry))
            throw new AccessDeniedException("Inactive plugin revision");
        return runtime.getObject();
    }

    public Map<String, JsonNode> pages(PluginSnapshot snapshot) {
        var result = new LinkedHashMap<String, JsonNode>();
        if (snapshot == null) return result;
        for (var item : json.readTree(snapshot.declaration()).path("extensions").path("summer.ui.menu@1")) {
            String id = item.path("id").asString();
            String client = item.path("clientCode").asString(PublishedDictionaryOptions.WEB_CLIENT);
            if (!snapshot.pages().containsKey(id) || !PublishedDictionaryOptions.isWebClient(client)
                    || ("plugins/" + snapshot.pluginId() + "/" + id).length() > 160)
                throw invalid();
            result.put(id, item);
        }
        return result;
    }

    public void validate(PluginSnapshot snapshot) {
        compile(snapshot, null, null, null, null, false);
    }

    private Entry compile(PluginSnapshot snapshot, PluginRuntime.Revision revision, String installation,
                          String publisher, String version, boolean enabled) {
        var ops = declaredOperations(snapshot);
        // Only preparation can establish handler provenance. A static package preview is never routable.
        if (ops.values().stream().anyMatch(op -> op.handler() == null)) throw invalid();
        return new Entry(revision, installation, publisher, version, enabled, snapshot, ops, pages(snapshot));
    }

    public Map<String, Operation> declaredOperations(PluginSnapshot snapshot) {
        var ops = new LinkedHashMap<String, Operation>();
        var resources = snapshot.dataResources();
        boolean versioned = snapshot.versionedData();
        var configuration = snapshot.configurationReads();
        var details = snapshot.details();
        var files = snapshot.fileGrants();
        boolean tenant = "TENANT".equals(snapshot.domain());
        String base = (tenant ? "/api/v1/enterprises/{enterpriseId}" : "/api/v1/platform")
                + "/plugins/" + snapshot.pluginId();
        for (var op : json.readTree(snapshot.declaration()).path("extensions").path("summer.http.endpoint@1")) {
            String method = op.path("method").asString("");
            String id = op.path("id").asString("");
            String path = op.path("path").asString("");
            String consumes = op.path("consumes").asString("");
            if (!Set.of("GET","POST","PATCH","PUT","DELETE").contains(method) ||
                    base.length()+path.length()>1024 || !path.matches("(/([a-zA-Z0-9_-]+|\\{[a-zA-Z][a-zA-Z0-9_]*}))+")
                    || !snapshot.endpoints().contains(id)
                    || !(consumes.isEmpty() || consumes.equals("application/json") && !method.equals("GET"))) throw invalid();
            PathPattern pattern;
            try {
                pattern = PathPatternParser.defaultInstance.parse(base + path);
            } catch (org.springframework.web.util.pattern.PatternParseException malformed) {
                throw invalid();
            }
            var fields = new LinkedHashSet<Field>();
            var names = new HashSet<String>();
            if (tenant) fields.add(field("enterpriseId","requestTextStyle",true,false,FieldSource.PATH));
            if (op.has("fields") && !op.get("fields").isArray()) throw invalid();
            for (var f : op.path("fields")) {
                String param = f.path("param").asString("");
                String style = f.path("style").asString("");
                boolean variable = path.contains("{" + param + "}");
                if (!names.add(param) || !param.matches("[a-zA-Z][a-zA-Z0-9_]{0,79}") ||
                        Set.of("enterpriseId","tenantId","pluginId","installId","revision").contains(param)
                        || !STYLES.contains(style) || f.has("required") && !f.get("required").isBoolean()
                        || f.has("nullable") && !f.get("nullable").isBoolean()) throw invalid();
                FieldSource[] sources;
                if (f.has("source")) {
                    var source = switch (f.path("source").asString("")) {
                        case "PATH" -> FieldSource.PATH;
                        case "PARAM" -> FieldSource.PARAM;
                        case "JSON" -> FieldSource.JSON;
                        default -> throw invalid();
                    };
                    if (variable != (source == FieldSource.PATH) || source == FieldSource.JSON && consumes.isEmpty())
                        throw invalid();
                    sources = new FieldSource[]{source};
                } else {
                    sources = variable ? new FieldSource[]{FieldSource.PATH} : new FieldSource[]{FieldSource.PARAM, FieldSource.JSON};
                }
                fields.add(field(param,style,variable || f.path("required").asBoolean(true),
                        !variable && f.path("nullable").asBoolean(false),sources));
            }
            for (String segment : path.split("/")) {
                if (segment.startsWith("{") && !names.contains(segment.substring(1,segment.length()-1))) throw invalid();
            }
            for (var existing : ops.values())
                if (method.equals(existing.method()) && overlap(existing.path(),path)) throw invalid();
            String identity = snapshot.handlers().get(id);
            String dataAction = op.path("resource").asString("") + "/" + op.path("action").asString("");
            // Expanding an operation's data access must create a new interface identity.
            var grants = new StringBuilder();
            for (var resource : resources) {
                if (!resource.read().contains(id) && !resource.write().contains(id)) continue;
                if (resource.read().contains(id)) grants.append("|read:").append(resource.id());
                if (resource.write().contains(id)) grants.append("|write:").append(resource.id());
                if (versioned) {
                    grants.append("|v2:").append(resource.primaryKey());
                    resource.columns().stream().map(c -> c.name() + ":" + c.type() + ":" + c.nullable())
                            .sorted().forEach(column -> grants.append('|').append(column));
                }
                if (resource.scope() != null)
                    grants.append("|scope:").append(resource.scope().owner()).append(':').append(resource.scope().department());
            }
            if (!grants.isEmpty())
                dataAction += "|jdbc:" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(grants.toString());
            if (details.containsKey(id))
                dataAction += "|detail:" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(details.get(id).canonical());
            var file = files.get(id);
            if (file != null) {
                dataAction += "|attachment:" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(file.canonical());
                // The host validates file bytes separately and strips them before invoking the controller.
                if (file.action() == com.abluepoint.summer.plugin.api.PluginFileGrant.Action.UPLOAD)
                    fields.add(field("content","pluginFileContent",true,false,FieldSource.JSON));
            }
            var read = configuration.get(id);
            if (read != null)
                dataAction += "|config:" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(read.canonical());
            ops.put(id,new Operation(id,method,path,consumes,pattern,Set.copyOf(fields),identity,dataAction));
        }
        return Map.copyOf(ops);
    }

    private static boolean overlap(String left, String right) {
        String[] a = left.split("/"), b = right.split("/");
        if (a.length != b.length) return false;
        for (int i=0; i<a.length; i++)
            if (!a[i].startsWith("{") && !b[i].startsWith("{") && !a[i].equals(b[i])) return false;
        return true;
    }

    private static Field field(String param, String style, boolean required, boolean nullable, FieldSource... sources) {
        return AnnotationUtils.synthesizeAnnotation(Map.of("param",param,"style",style,"required",required,
                "nullable",nullable,"sources", sources), Field.class, null);
    }

    private static SummerException invalid() {
        return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT,"Invalid plugin operation, field or page");
    }
}
