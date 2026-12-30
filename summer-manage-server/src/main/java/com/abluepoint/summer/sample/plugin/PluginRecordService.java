package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import com.abluepoint.summer.sample.resource.PluginRecordSource;
import org.springframework.stereotype.Service;
import java.util.Map;

@Service
final class PluginRecordService implements PluginRecordSource {
    private final PluginDataSources sources;
    private final PluginDetailCache cache;

    PluginRecordService(PluginDataSources sources, PluginDetailCache cache) {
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
}
