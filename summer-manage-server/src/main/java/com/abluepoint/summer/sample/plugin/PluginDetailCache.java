package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.cache.CachePolicy;
import com.abluepoint.summer.cache.CacheScope;
import com.abluepoint.summer.cache.SummerCacheManager;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginDetail;
import com.abluepoint.summer.plugin.spi.PluginResult;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import com.abluepoint.summer.sample.resource.PluginRecordSource.Call;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Cache only serialized projections. A hit never substitutes for the database visibility checks. */
@Component
final class PluginDetailCache {
    private final SummerCacheManager cache;
    private final JsonMapper json;
    private final Cache<String, AtomicInteger> admissions = Caffeine.newBuilder().maximumSize(4096)
            .expireAfterWrite(Duration.ofSeconds(1)).build();

    PluginDetailCache(SummerCacheManager cache, JsonMapper json) {
        this.cache = cache;
        this.json = json;
    }

    Map<String,?> read(Call call, PluginDetail detail, PluginRows rows) {
        var entry = call.entry();
        if (!call.operation().equals(detail.id())) throw new SummerException(CommonReturnCode.FORBIDDEN);
        var range = call.range(detail.resource());
        var stamp = rows.stamp(call.tenant(),call.id(),range);
        String proof = CacheScope.digest(call.delegation(),json.writeValueAsString(range),
                stamp.instance(),Long.toString(stamp.change()),Long.toString(stamp.version()));
        var scope = new CacheScope(CachePolicy.Scope.USER, "TENANT:" + call.tenant(), range.currentDepartment(),
                call.actor(), proof);
        String key = CacheScope.digest(entry.id(),entry.installId(),entry.version(),entry.revision().artifactDigest(),
                Long.toString(entry.revision().revision()),detail.canonical(),"json-v1",call.id());
        // Bound admissions by plugin, independent of tenant and key. Excess requests still get an authorized read.
        boolean admitted = admissions.get(entry.id(), ignored -> new AtomicInteger()).incrementAndGet() <= 128;
        java.util.function.Supplier<String> load = () ->
                json.writeValueAsString(rows.projection(call.tenant(),call.id(),range,stamp));
        String value = admitted ? cache.get(scope,"plugin-user",key,String.class,load) : load.get();
        if (!range.equals(call.range(detail.resource()))) throw new SummerException(CommonReturnCode.FORBIDDEN);
        if (!stamp.equals(rows.stamp(call.tenant(),call.id(),range))) throw new SummerException(CommonReturnCode.CONFLICT);
        return new PluginResult(json.readValue(value, json.getTypeFactory()
                .constructMapType(Map.class,String.class,Object.class))).values();
    }
}
