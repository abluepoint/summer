package com.abluepoint.summer.sample.authorization.infrastructure.migration;

import com.abluepoint.summer.sample.storage.OperatorFiles;
import java.nio.file.*;
import java.util.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Separate from LEGACY migration and ordinary bootstrap. Explicit local operator action only. */
@Component
@ConditionalOnProperty("summer.sample.authorization.recovery.command")
public class ControlledDomainModeRecoveryCommand implements ApplicationRunner {
  private static final String PREFIX="summer.sample.authorization.recovery.";
  private final ControlledDomainModeRecovery recovery;
  private final ObjectMapper json;
  private final Environment environment;

  public ControlledDomainModeRecoveryCommand(ControlledDomainModeRecovery recovery,
      ObjectMapper json,Environment environment) {
    this.recovery=recovery; this.json=json; this.environment=environment;
  }

  @Override
  public void run(ApplicationArguments arguments) throws Exception {
    var files = new OperatorFiles(environment, PREFIX);
    Path output = files.newReport();
    Map<String,Object> report;
    switch(environment.getRequiredProperty(PREFIX+"command")) {
      case "inspect" -> report=recovery.inspect(environment.getRequiredProperty(PREFIX+"domain-key"));
      case "inspect-all-managed" -> report=recovery.inspectAllManaged();
      case "recover-approved" -> {
        var approval = files.approval(262144);
        report=recovery.execute(json.readValue(approval.bytes(),ControlledDomainModeRecovery.Approval.class),approval.hash(),
            files.protectedFile("restore-receipt-file", 262144));
      }
      default -> throw new IllegalArgumentException("Unknown managed mode recovery command");
    }
    OperatorFiles.writeReport(output, json.writeValueAsString(report));
  }
}
