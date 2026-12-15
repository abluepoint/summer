package com.abluepoint.summer.sample.development;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThat;

class AgentFailureTest {
    private final AgentExecutionController controller =
            new AgentExecutionController(null, null, null, () -> "agent-request", null, null);

    @Test void statusAndRecoveryReflectTheRejection() {
        check(400, 10003, "CORRECT_INPUT");
        check(403, 20001, "CONTACT_ADMIN");
        check(404, 30112, "REFRESH");
        check(409, 30113, "NONE");
        check(413, 10001, "CORRECT_INPUT");
        check(429, 30004, "RETRY_LATER");
        check(503, 40109, "RETRY_LATER");
        var offline = controller.rejected(new ResponseStatusException(HttpStatus.CONFLICT, "offline",
                new SummerException(SampleTransportReturnCode.AGENT_RUNTIME_OFFLINE)));
        assertThat(offline.getStatusCode().value()).isEqualTo(503);
        assertThat(offline.getBody().code()).isEqualTo(40112);
        assertThat(offline.getBody().error().recoveryAction().name()).isEqualTo("RETRY_LATER");
    }

    private void check(int status, int code, String action) {
        var result = controller.rejected(new ResponseStatusException(HttpStatus.valueOf(status), "reason"));
        assertThat(result.getStatusCode().value()).isEqualTo(status);
        assertThat(result.getBody().code()).isEqualTo(code);
        assertThat(result.getBody().requestId()).isEqualTo("agent-request");
        assertThat(result.getBody().error().recoveryAction().name()).isEqualTo(action);
    }
}
