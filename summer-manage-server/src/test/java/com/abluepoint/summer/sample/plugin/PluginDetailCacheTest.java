package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.cache.*;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.*;
import com.abluepoint.summer.plugin.spring.api.PluginRows;
import com.abluepoint.summer.sample.resource.PluginPublications.Entry;
import com.abluepoint.summer.sample.resource.PluginRecordSource.Call;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PluginDetailCacheTest {
    private final RedisCacheStore redis = mock(RedisCacheStore.class);
    private final CacheVersions versions = mock(CacheVersions.class);
    private final PluginRows rows = mock(PluginRows.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final PluginInvocation access = mock(PluginInvocation.class);
    private final String instance = UUID.randomUUID().toString();
    private final PluginRows.Stamp first = new PluginRows.Stamp(instance,1,1);
    private final PluginDetail detail = new PluginDetail("detail","asset","version",List.of("id","name","version"));
    private final Duration ttl = Duration.ofSeconds(10);
    private final SummerCacheManager manager = new SummerCacheManager("tests",
            Map.of("plugin-user",new CachePolicy(CachePolicy.Scope.USER, CachePolicy.Consistency.STRICT,
                    ttl,ttl,ttl,100,16384,false,false,ttl,false,0)),name->{throw new AssertionError();},json,redis,versions);
    private final PluginDetailCache cache = new PluginDetailCache(manager,json);

    private Call call(String plugin, String tenant, String actor, String install, long rev, String version) {
        var entry = new Entry(new PluginRuntime.Revision(plugin,"digest-"+version,rev),install,"test",
                version,true,null,Map.of(),Map.of());
        when(access.records("asset","read")).thenReturn(new PluginInvocation.Records(1,true,false,actor,Set.of(),null));
        return new Call(entry,"detail",tenant,actor,"read","same",access);
    }

    @Test void immutablePayloadsSeparatePluginsTenantsSubjectsVersionsInstallationsAndRevisions() {
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(first);
        var counter = new java.util.concurrent.atomic.AtomicInteger();
        when(rows.projection(anyString(),anyString(),any(),any())).thenAnswer(i->Map.of("name","asset-"+counter.incrementAndGet()));
        var a = call("one","alpha","alice","i1",1,"2.1.0");
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("asset-1");
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("asset-1");
        assertThatThrownBy(()->cache.read(a,detail,rows).clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(cache.read(call("two","alpha","alice","i1",1,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-2");
        assertThat(cache.read(call("one","beta","alice","i1",1,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-3");
        assertThat(cache.read(call("one","alpha","bob","i1",1,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-4");
        assertThat(cache.read(call("one","alpha","alice","i1",2,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-5");
        assertThat(cache.read(call("one","alpha","alice","i2",1,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-6");
        assertThat(cache.read(call("one","alpha","alice","i2",1,"2.2.0"),detail,rows).get("name")).isEqualTo("asset-7");
        assertThat(cache.read(call("one","alpha","alice","i3",2,"2.1.0"),detail,rows).get("name")).isEqualTo("asset-8");
        verifyNoInteractions(redis);
        verify(access,atLeast(20)).requireActive();
    }

    @Test void durableProofChangesBypassOldValuesEvenWhenInvalidationTransportIsDown() {
        var a = call("one","alpha","alice","i1",1,"2.1.0");
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(first);
        when(rows.projection(anyString(),anyString(),any(),any())).thenReturn(
                Map.of("name","old"),Map.of("name","changed"),Map.of("name","recreated"),Map.of("name","unavailable"));
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("old");
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(new PluginRows.Stamp(instance,2,2));
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("changed");
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(new PluginRows.Stamp(UUID.randomUUID().toString(),1,1));
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("recreated");
        when(versions.current(any())).thenThrow(new IllegalStateException("unavailable"));
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(new PluginRows.Stamp(instance,3,3));
        assertThat(cache.read(a,detail,rows).get("name")).isEqualTo("unavailable");
        doThrow(new SummerException(com.abluepoint.summer.common.error.CommonReturnCode.FORBIDDEN)).when(access).requireActive();
        assertThatThrownBy(()->cache.read(a,detail,rows)).isInstanceOf(SummerException.class);
        verifyNoInteractions(redis);
    }

    @Test void aConcurrentChangeOrRevocationDuringLookupNeverReturnsAPreviousProjection() {
        var call = call("one","alpha","alice","i1",1,"2.1.0");
        var next = new PluginRows.Stamp(instance,2,2);
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(first,next);
        when(rows.projection(anyString(),anyString(),any(),any())).thenReturn(Map.of("name","old"));
        assertThatThrownBy(() -> cache.read(call,detail,rows)).isInstanceOf(SummerException.class);
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(first);
        when(access.records("asset","read")).thenReturn(
                new PluginInvocation.Records(1,true,false,"alice",Set.of(),null),
                new PluginInvocation.Records(2,false,false,"alice",Set.of(),null));
        assertThatThrownBy(() -> cache.read(call,detail,rows)).isInstanceOf(SummerException.class);
        verify(rows,times(1)).projection(anyString(),anyString(),any(),any());
    }

    @Test void anUnavailableRedisTransportDoesNotParticipateInUserDetailReads() {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var down = mock(RedisCacheStore.class, invocation -> {
            attempts.incrementAndGet();
            throw new org.springframework.data.redis.RedisConnectionFailureException("offline fixture");
        });
        var local = new CachePolicy(CachePolicy.Scope.USER, CachePolicy.Consistency.STRICT,
                ttl,ttl,ttl,16,4096,false,false,ttl,false,0);
        var remote = new CachePolicy(CachePolicy.Scope.TENANT, CachePolicy.Consistency.BOUNDED,
                ttl,ttl,ttl,16,4096,true,false,ttl,false,0);
        var unavailable = new SummerCacheManager("test",Map.of("plugin-user",local,"probe",remote),
                name -> { throw new AssertionError(); },json,down,versions);
        assertThat(unavailable.get(CacheScope.tenant("alpha"),"probe","key",String.class,()->"source")).isEqualTo("source");
        int failures=attempts.get();
        assertThat(failures).isPositive();
        var details = new PluginDetailCache(unavailable,json);
        var a=call("one","alpha","alice","install",1,"2.1.0");
        when(rows.stamp(anyString(),anyString(),any())).thenReturn(first);
        when(rows.projection(anyString(),anyString(),any(),any())).thenReturn(Map.of("name","verified"));
        for(int i=0;i<2;i++) assertThat(details.read(a,detail,rows).get("name")).isEqualTo("verified");
        assertThat(unavailable.statistics().localHits()).isOne();
        assertThat(attempts.get()).isEqualTo(failures);
        verify(rows,times(4)).stamp(anyString(),anyString(),any());
    }
}
