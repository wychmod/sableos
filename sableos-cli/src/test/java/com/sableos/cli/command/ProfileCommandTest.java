package com.sableos.cli.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code sableos profile create} 的骨架必须带计划约定。
 *
 * <p>骨架是新建 Agent 的唯一起点：约定写在这里，新 Agent 才天然知道复杂任务要先写可验收的计划。 这条用例锁住它，避免后续改骨架时把约定悄悄丢掉。
 */
class ProfileCommandTest {

  @Test
  @DisplayName("新建 Agent 骨架包含任务计划约定")
  void create_writesSkeletonWithPlanningGuidance() throws Exception {
    Path root = Files.createTempDirectory("sableos-profile-create-");
    root.toFile().deleteOnExit();
    String previous = System.getProperty(Workspace.ROOT_PROPERTY);
    System.setProperty(Workspace.ROOT_PROPERTY, root.toString());
    try {
      ProfileCommand.CreateCommand command = new ProfileCommand.CreateCommand();
      command.name = "plan-demo";
      assertThat(command.call()).isZero();
    } finally {
      if (previous == null) {
        System.clearProperty(Workspace.ROOT_PROPERTY);
      } else {
        System.setProperty(Workspace.ROOT_PROPERTY, previous);
      }
    }

    Path markdown = root.resolve("agents").resolve("plan-demo").resolve("AGENT.md");
    assertThat(markdown).exists();

    String skeleton = Files.readString(markdown, StandardCharsets.UTF_8);
    assertThat(skeleton).contains("任务计划约定");
    assertThat(skeleton).contains("todo_write");
    assertThat(skeleton).contains("完成依据");
    assertThat(skeleton).contains("简单问题可以直接处理");
  }
}
