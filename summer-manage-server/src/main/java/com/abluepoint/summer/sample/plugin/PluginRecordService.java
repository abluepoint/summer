package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import com.abluepoint.summer.sample.resource.PluginRecordSource;
import com.abluepoint.summer.sample.storage.PluginFileStore;
import org.springframework.stereotype.Service;
import java.util.Base64;
import java.util.Map;

@Service
final class PluginRecordService implements PluginRecordSource {
    private final PluginDataSources sources;
    private final PluginDetailCache cache;

    private final PluginFileStore files;

    PluginRecordService(PluginDataSources sources, PluginDetailCache cache, PluginFileStore files) {
        this.files = files;
        this.sources = sources;
        this.cache = cache;
    }

    @Override public Map<String,?> detail(Call call) {
        var entry = call.entry();
        var detail = entry.snapshot().details().get(call.operation());
        if (detail == null || call.tenant() == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
        var rows = PluginRows.open(sources.find(entry.id()),entry.snapshot(),call.operation(),detail.id());
        return cache.read(call,detail,rows);
    }

    @Override public Object attachment(Call call, String reference, String name, String content, String key) {
        var entry = call.entry();
        var grant = entry.snapshot().fileGrants().get(call.operation());
        if (grant == null || call.tenant() == null) throw new SummerException(CommonReturnCode.FORBIDDEN);
        if (grant.action().needsReference() && (reference == null ||
                !reference.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")))
            throw new SummerException(CommonReturnCode.INVALID_ARGUMENT);
        var detail = grant.detail();
        var range = call.range(detail.resource());
        var rows = PluginRows.open(sources.find(entry.id()),entry.snapshot(),call.operation(),detail.id());
        var current = rows.stamp(call.tenant(),call.id(),range);
        var binding = new PluginFileStore.Binding(entry.id(),entry.installId(),call.tenant(),call.actor(),
                detail.resource(),call.id(),current.instance(),grant.category());
        Object result = switch (grant.action()) {
            case UPLOAD -> files.upload(binding,name,decode(content),key);
            case LINK -> files.link(binding,reference);
            case LIST -> files.list(binding);
            case DOWNLOAD -> {
                var file = files.download(binding,reference);
                yield Map.of("reference",file.reference(),"content",Base64.getEncoder().encodeToString(file.bytes()));
            }
            case DELETE -> {
                files.delete(binding,reference);
                yield Map.of("deleted",true);
            }
        };
        if (!range.equals(call.range(detail.resource()))) throw new SummerException(CommonReturnCode.FORBIDDEN);
        if (!current.equals(rows.stamp(call.tenant(),call.id(),range))) throw new SummerException(CommonReturnCode.CONFLICT);
        return result;
    }

    private static byte[] decode(String content) {
        if (content == null || content.length() > 349528) throw new SummerException(CommonReturnCode.INVALID_ARGUMENT);
        try {
            return Base64.getDecoder().decode(content);
        } catch (IllegalArgumentException malformed) {
            throw new SummerException(CommonReturnCode.INVALID_ARGUMENT);
        }
    }
}
