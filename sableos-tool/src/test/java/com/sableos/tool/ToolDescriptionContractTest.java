package com.sableos.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.tool.builtin.FileTools;
import com.sableos.tool.sandbox.PermissiveSandbox;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 037 US1（FR-001）：三个写类工具的<b>模型可见描述</b>必须写明各自适用场景。
 *
 * <p>为什么单独钉住关键词：描述是模型选工具的唯一依据，改回「把内容写入指定路径的文件（覆盖写）」这类模糊表述后代码照常编译、
 * 其它测试照常通过，只有实际跑模型才会发现它用整文件覆盖去做单处修改。这里把 spec 里的三条场景变成可执行断言。
 */
class ToolDescriptionContractTest {

  private final ToolRegistry registry = registryWithFileTools();

  private static ToolRegistry registryWithFileTools() {
    ToolRegistry registry = new ToolRegistry();
    registry.registerAnnotated(new FileTools(new PermissiveSandbox()));
    return registry;
  }

  @Test
  @DisplayName("write_file 说明新建/整文件覆盖，并明确指向 edit_file 与 multi_edit")
  void writeFileDescriptionNamesItsScenariosAndAlternatives() {
    String description = registry.find("write_file").getDescription();

    assertThat(description).contains("新建文件");
    assertThat(description).contains("整文件覆盖");
    assertThat(description).as("只改一处时必须指向 edit_file，不能靠模型自己猜").contains("edit_file");
    assertThat(description).contains("multi_edit");
    assertThat(description).as("要明确劝阻用整文件覆盖做单处修改").contains("不要用它");
  }

  @Test
  @DisplayName("edit_file 说明「已有文件里定位一处做精确替换」")
  void editFileDescriptionNamesSingleSpotReplacement() {
    String description = registry.find("edit_file").getDescription();

    assertThat(description).contains("已有文件");
    assertThat(description).contains("一处");
    assertThat(description).contains("精确替换");
    assertThat(description).as("多处改动应指向 multi_edit").contains("multi_edit");
  }

  @Test
  @DisplayName("multi_edit 说明「同一文件内多处精确替换，一次提交」")
  void multiEditDescriptionNamesMultiSpotSingleCommit() {
    String description = registry.find("multi_edit").getDescription();

    assertThat(description).contains("同一文件");
    assertThat(description).contains("多处精确替换");
    assertThat(description).contains("一次提交");
    assertThat(description).as("单处改动应指向 edit_file").contains("edit_file");
  }

  @Test
  @DisplayName("三个写类工具的描述互不相同，避免模型把它们当成同一件事")
  void writeToolDescriptionsAreDistinct() {
    String write = registry.find("write_file").getDescription();
    String edit = registry.find("edit_file").getDescription();
    String multi = registry.find("multi_edit").getDescription();

    assertThat(write).isNotEqualTo(edit);
    assertThat(edit).isNotEqualTo(multi);
    assertThat(write).isNotEqualTo(multi);
  }
}
