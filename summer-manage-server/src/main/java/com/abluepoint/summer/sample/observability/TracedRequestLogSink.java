package com.abluepoint.summer.sample.observability;

import com.abluepoint.summer.mvc.logging.RequestLogRecord;
import com.abluepoint.summer.mvc.logging.RequestLogSink;
import com.abluepoint.summer.sample.node.ServiceNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Consumes the MVC snapshot only. Monitoring never emits request bodies. */
final class TracedRequestLogSink implements RequestLogSink {
    private static final Logger log = LoggerFactory.getLogger("com.abluepoint.summer.mvc.requestlog");

    private final ServiceNode node;

    TracedRequestLogSink(ServiceNode node) {
        this.node = node;
    }

    @Override
    public void record(RequestLogRecord record) {
        log.info("http_request requestId={} method={} path={} status={} durationMs={} returnCode={} messageKey={} recoveryAction={} traceId={} service_name={} server_ip={} server_port={}",
                record.requestId(), record.method(), record.path(), record.status(),
                record.durationMillis(), record.returnCode(), record.messageKey(), record.recoveryAction(), TraceCorrelation.currentTraceId(),
                node.serviceName(), node.serverIp(), node.serverPort());
    }
}
