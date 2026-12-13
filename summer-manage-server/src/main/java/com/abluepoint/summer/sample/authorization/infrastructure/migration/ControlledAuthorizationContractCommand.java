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

/** An explicit offline operator action; ordinary startup never contracts storage. */
@Component
@ConditionalOnProperty("summer.sample.authorization.contract.command")
public class ControlledAuthorizationContractCommand implements ApplicationRunner {
  private static final String PREFIX="summer.sample.authorization.contract.";
  private final ControlledAuthorizationContract contract;
  private final ControlledDomainModeRecovery backup;
  private final ObjectMapper json;
  private final Environment environment;

  public ControlledAuthorizationContractCommand(ControlledAuthorizationContract contract,
      ControlledDomainModeRecovery backup,ObjectMapper json,Environment environment) {
    this.contract=contract;this.backup=backup;this.json=json;this.environment=environment;
  }

  @Override
  public void run(ApplicationArguments arguments) throws Exception {
    var files = new OperatorFiles(environment, PREFIX);
    Path output = files.newReport();
    Map<String,Object> report;
    switch(environment.getRequiredProperty(PREFIX+"command")) {
      case "inspect" -> report=backup.inspectAllManaged();
      case "contract-approved" -> {
        var approval = files.approval(262144);
        report=contract.execute(json.readValue(approval.bytes(),ControlledAuthorizationContract.Approval.class),approval.hash(),
            files.protectedFile("restore-receipt-file", 262144),files.protectedFile("management-receipt-file", 262144));
      }
      default -> throw new IllegalArgumentException("Unknown authorization storage-contract command");
    }
    OperatorFiles.writeReport(output, json.writeValueAsString(report));
  }
}
