package com.sableos.tool.builtin;

import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 搜索类工具的目录排除配置（{@code sableos.tools.search.*}，037 US4）。
 *
 * <p>默认<b>空</b>：不排除任何目录，{@code grep} / {@code glob} 的行为与 037 之前完全一致（FR-010）。 键名与语义见 {@link
 * SearchExclusions}：每项是一条相对路径段序列（{@code node_modules}、{@code build/generated}），
 * 目录相对搜索根的尾部路径段命中即在遍历进入前跳过。两个工具共用同一份规则。
 *
 * <p>防御性拷贝为不可变列表，避免 SpotBugs {@code EI_EXPOSE_REP}（对齐 {@code FileSandboxProperties} 先例）。
 */
@ConfigurationProperties(prefix = "sableos.tools.search")
public record SearchToolProperties(List<String> exclude) {

  public SearchToolProperties {
    exclude =
        (exclude == null)
            ? List.of()
            : List.copyOf(exclude.stream().filter(Objects::nonNull).toList());
  }

  /** 归一化后的排除规则；空配置返回 {@link SearchExclusions#NONE}。 */
  public SearchExclusions exclusions() {
    return SearchExclusions.of(exclude);
  }
}
