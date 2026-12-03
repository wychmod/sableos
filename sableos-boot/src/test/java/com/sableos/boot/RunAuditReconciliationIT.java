package com.sableos.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.cli.SableOsRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 没有 run_id 的历史审计行必须标成关联不可用。 */
@Tag("integration")
@SpringBootTest(classes = SableOsRuntime.class)
class RunAuditReconciliationIT {

  private static final Path WORKSPACE = temp();

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("workspace.root", WORKSPACE::toString);
  }

  @Autowired private LlmCallRepository llmCalls;
  @Autowired private JpaRunAuditReader reader;

  @Test
  void legacyRowWithoutRunIdIsMarkedUnavailable() {
    LlmCall call = new LlmCall();
    call.setSessionId("legacy");
    call.setProvider("mock");
    call.setModel("mock-model");
    call.setSuccess(true);
    call.setDurationMs(1);
    LlmCall saved = llmCalls.save(call);
    var described = reader.describeLlmCall(saved.getId());
    assertThat(described.runId()).isNull();
    assertThat(described.runAssociationAvailable()).isFalse();
  }

  private static Path temp() {
    try {
      return Files.createTempDirectory("sableos-018-audit");
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }
}
