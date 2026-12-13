package com.abluepoint.summer.sample.authorization.infrastructure.migration;

import com.abluepoint.summer.sample.storage.OperatorFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Disabled unless an operator explicitly selects inspect/enroll and new output paths. */
@Component
@ConditionalOnProperty("summer.sample.authorization.upgrade.command")
public class ControlledLegacyEnrollmentCommand implements ApplicationRunner {
  private static final String PREFIX = "summer.sample.authorization.upgrade.";
  private final ControlledLegacyEnrollment enrollment;
  private final ObjectMapper json;
  private final Environment environment;
  private final ControlledWriterFence fence;
  private final ControlledAuthorizationCutover cutover;
  private final com.abluepoint.summer.sample.authorization.application.migration.AuthorizationMigrationService migration;

  public ControlledLegacyEnrollmentCommand(ControlledLegacyEnrollment enrollment,
      ObjectMapper json, Environment environment, ControlledWriterFence fence,
      com.abluepoint.summer.sample.authorization.application.migration.AuthorizationMigrationService migration,
      ControlledAuthorizationCutover cutover) {
    this.enrollment = enrollment;
    this.json = json;
    this.environment = environment;
    this.fence = fence;
    this.migration = migration;
    this.cutover = cutover;
  }

  @Override
  public void run(ApplicationArguments arguments) throws Exception {
    var files = new OperatorFiles(environment, PREFIX);
    Path output = files.newReport();
    Path artifact = Path.of(environment.getRequiredProperty(PREFIX + "bridge-artifact"));
    Map<String, Object> report;
    switch (environment.getRequiredProperty(PREFIX + "command")) {
      case "inspect" -> report = enrollment.inspect(artifact);
      case "enroll" -> {
        var approval = files.approval(262144);
        report = enrollment.enroll(artifact,
            json.readValue(approval.bytes(), ControlledLegacyEnrollment.Approval.class), approval.hash());
      }
      case "fence" -> {
        var input = files.approval(262144);
        report=fence.fence(json.readValue(input.bytes(),ControlledWriterFence.Approval.class),input.hash(),
            Path.of(environment.getRequiredProperty(PREFIX+"execution-receipt-file")));
      }
      case "verify-fence" -> report=Map.of("fence",fence.requireSnapshot(
          environment.getRequiredProperty(PREFIX+"snapshot-id")),"cutoverAuthorized",false);
      case "inspect-cutover" -> report=cutover.inspect(environment.getRequiredProperty(PREFIX+"snapshot-id"));
      case "cutover-approved" -> {
        var input = files.approval(262144);
        var approval=json.readValue(input.bytes(),ControlledAuthorizationCutover.Approval.class);
        report=cutover.execute(approval,input.hash(),
            Files.readAllBytes(Path.of(environment.getRequiredProperty(PREFIX+"restore-receipt-file"))),
            approval.purpose().equals("PRODUCTION_CUTOVER")?Files.readAllBytes(Path.of(
                environment.getRequiredProperty(PREFIX+"comparison-inputs-file"))):null);
      }
      case "stage-approved" -> {
        var approved=json.readTree(files.approval(262144).bytes());
        if(!approved.path("format").asString().equals("summer-managed-upgrade-stage/1")
            || !approved.path("purpose").asString().equals("STAGE_FROZEN_ENTERPRISE"))
          throw new IllegalArgumentException("Explicit frozen staging approval required");
        String snapshot=approved.path("snapshotId").asString();
        String fingerprint=approved.path("sourceFingerprint").asString();
        String actor=approved.path("actor").asString();
        if(!cutover.actualArtifactHash().equals(approved.path("targetArtifactSha256").asString()))
          throw new IllegalArgumentException("Exact executing target artifact approval required before staging");
        fence.requireSnapshot(snapshot);
        if(!migration.readFrozenInput(snapshot).sourceFingerprint().equals(fingerprint))
          throw new IllegalArgumentException("Staging approval fingerprint mismatch");
        var resolution=migration.resolveRuntime(snapshot,actor);
        int batches=environment.getProperty(PREFIX+"maximum-batches",Integer.class,1);
        int size=environment.getProperty(PREFIX+"batch-size",Integer.class,100);
        if(batches<1||batches>10000)throw new IllegalArgumentException("Bounded staging batches required");
        Map<String,Object> checkpoint=Map.of();
        for(int batch=0;batch<batches;batch++) {
          fence.requireSnapshot(snapshot);
          checkpoint=migration.stageFrozen(snapshot,fingerprint,size,actor);
          if(java.util.Set.of("STAGED","DATA_PENDING").contains(checkpoint.get("status")))break;
        }
        report=Map.of("runtimeResolution",resolution,"checkpoint",checkpoint,"cutoverAuthorized",false);
      }
      default -> throw new IllegalArgumentException("Unknown controlled upgrade command");
    }
    OperatorFiles.writeReport(output, json.writeValueAsString(report));
  }
}
