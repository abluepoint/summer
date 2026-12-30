package com.abluepoint.summer.sample.resource;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginInvocation;
import java.util.Map;

/** Bound by the authenticated dispatcher. No identity, tenant or resource can be chosen by a plugin. */
public interface PluginRecordSource {
    record Call(PluginPublications.Entry entry, String operation, String tenant, String actor, String delegation,
                String id, PluginInvocation access) {
        public PluginInvocation.Records range(String resource) {
            access.requireActive();
            var range = access.records(resource,"read");
            if (!entry.enabled() || tenant == null || !actor.equals(range.subject()) || range.empty())
                throw new SummerException(CommonReturnCode.FORBIDDEN);
            return range;
        }
    }

    Map<String,?> detail(Call call);
    Object attachment(Call call, String reference, String name, String content, String idempotencyKey);
}
