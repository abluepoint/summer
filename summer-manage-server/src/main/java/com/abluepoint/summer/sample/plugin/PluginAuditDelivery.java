package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.spring.api.PluginJournal;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import com.abluepoint.summer.sample.resource.PluginBusinessAudits;
import com.abluepoint.summer.sample.resource.PluginPublications.Entry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Deliver only committed events. Do not turn delivery failures into business write failures. */
@Service
final class PluginAuditDelivery implements PluginBusinessAudits {
    private static final Logger LOG = LoggerFactory.getLogger(PluginAuditDelivery.class);
    private final PluginDataSources sources;
    private final CustomerAuditService audit;

    PluginAuditDelivery(PluginDataSources sources, CustomerAuditService audit) {
        this.sources = sources;
        this.audit = audit;
    }

    @Override public synchronized void afterCommit(Entry entry) {
        try {
            PluginJournal.deliver(sources.find(entry.id()), entry.snapshot(), entry.installId(), audit::recordPluginWrite);
        } catch (RuntimeException unavailable) {
            LOG.warn("Plugin {} audit delivery pending ({})", entry.id(), unavailable.getClass().getSimpleName());
        }
    }

    PluginJournalView inspect(Entry entry) {
        if (!entry.snapshot().hasJournal()) return null;
        try {
            var stats = PluginJournal.inspect(sources.find(entry.id()), entry.snapshot(), entry.installId());
            return new PluginJournalView(stats.pending() > 0 ? "PENDING" : "READY", stats.committed(), stats.pending());
        } catch (RuntimeException unavailable) {
            return new PluginJournalView("UNAVAILABLE", null, null);
        }
    }

    void requireDelivered(Entry entry) {
        var stats = inspect(entry);
        if (stats != null && !"READY".equals(stats.status()))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请先核对数据源并完成插件业务审计投递");
    }
}
