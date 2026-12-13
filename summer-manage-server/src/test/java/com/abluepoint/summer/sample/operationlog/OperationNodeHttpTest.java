package com.abluepoint.summer.sample.operationlog;

import com.abluepoint.summer.mvc.filter.RequestCorrelationFilter;
import com.abluepoint.summer.sample.customer.CustomerAuditService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"spring.application.name=test-service", "POD_IP=10.42.3.17",
        "server.port=8210"})
class OperationNodeHttpTest {
    @Autowired OperationLogInterceptor interceptor;
    @Autowired CustomerAuditService audit;
    @Autowired JdbcTemplate db;

    @RestController
    class UnlinkedController {
        @Logable
        @GetMapping("/unlinked")
        String inspect() { return "ok"; }
    }

    @Test
    void httpAndBackgroundWritesUseThePodIpAndIgnoreProxyAndClientAddresses() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new UnlinkedController())
                .addFilters(new RequestCorrelationFilter()).addInterceptors(interceptor).build();
        mvc.perform(get("/unlinked").header("X-Request-Id", "node-http")
                .header("Host", "external.example:443").header("X-Forwarded-For", "198.51.100.90")
                .header("X-Forwarded-Port", "443").header("POD_IP", "203.0.113.15")
                .with(request -> {
                    request.setLocalAddr("127.0.0.1");
                    request.setLocalPort(8210);
                    return request;
                })).andExpect(status().isOk());
        var http = row("node-http");
        assertThat(http.get("action")).isEqualTo("GET /unlinked");
        assertThat(http.get("result")).isEqualTo("SUCCESS");

        java.util.concurrent.CompletableFuture.runAsync(() ->
                audit.recordResourceFailure("job", "JOB_FAILED", "node-task", null, "failed")).join();
        var task = row("node-task");
        assertThat(task.get("result")).isEqualTo("FAILURE");
    }

    private Map<String, Object> row(String requestId) {
        var row = db.queryForMap("select * from summer_op_log where request_id=?", requestId);
        assertThat(row.get("table_name")).isNull();
        assertThat(row.get("field_name")).isNull();
        assertThat(row.get("service_name")).isEqualTo("test-service");
        assertThat(row.get("server_ip")).isEqualTo("10.42.3.17");
        assertThat(row.get("server_port")).isEqualTo(8210);
        assertThat(row).doesNotContainKeys("node_id", "instance_id", "host_name", "process_id", "process_started_at");
        return row;
    }
}
