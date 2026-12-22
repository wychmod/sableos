package com.sableos.cli.command;

import com.sableos.provider.ProvidersProperties;
import java.util.List;
import picocli.CommandLine.Command;

/**
 * 轻命令：列出已配置的 Provider（与运行期同源的 {@code sableos.providers}）。不起 Spring。
 *
 * <p>只读展示配置的 provider 名、类型与可选默认模型，**不做类型扫描**（宪法 IV：Provider 显式映射）。运行期的真实注册与凭证解析归 ProviderService（16
 * 节）。
 */
@Command(
    name = "provider",
    description = "Provider 相关操作",
    mixinStandardHelpOptions = true,
    subcommands = ProviderListCommand.ListCommand.class)
public class ProviderListCommand implements Runnable {

  @Override
  public void run() {
    new picocli.CommandLine(this).usage(System.out);
  }

  @Command(name = "list", description = "列出已配置的 Provider", mixinStandardHelpOptions = true)
  static class ListCommand implements Runnable {

    @Override
    public void run() {
      List<ProvidersProperties.Provider> providers;
      try {
        providers = CliProviders.loadProviders();
      } catch (IllegalStateException e) {
        System.err.println(e.getMessage());
        return;
      }
      if (providers.isEmpty()) {
        System.out.println("暂无 provider 配置（sableos.providers 为空）。");
        System.out.println("凭证走环境变量占位；在此登记 name/type 后即可被 Profile 按名引用。");
        return;
      }
      System.out.printf("%-20s %-12s %s%n", "NAME", "TYPE", "DEFAULT_MODEL");
      for (ProvidersProperties.Provider provider : providers) {
        System.out.printf(
            "%-20s %-12s %s%n",
            safe(provider.name()), safe(provider.effectiveType()), safe(provider.defaultModel()));
      }
    }

    private static String safe(String value) {
      return value == null ? "" : value.replaceAll("[\r\n]", "_");
    }
  }
}
