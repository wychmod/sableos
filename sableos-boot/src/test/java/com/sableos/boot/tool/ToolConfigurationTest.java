package com.sableos.boot.tool;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.sableos.tool.interaction.ConsoleUserInteraction;
import com.sableos.tool.interaction.UnsupportedUserInteraction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 033：无人值守开关必须覆盖 chat 的控制台交互装配。 */
class ToolConfigurationTest {

  @Test
  @DisplayName("unattended=true + 非 Web → UnsupportedUserInteraction")
  void unattendedNonWebUsesUnsupported() {
    assertInstanceOf(
        UnsupportedUserInteraction.class, ToolConfiguration.resolveUserInteraction(false, true));
  }

  @Test
  @DisplayName("unattended=false + 非 Web → 保持 ConsoleUserInteraction")
  void attendedNonWebKeepsConsole() {
    assertInstanceOf(
        ConsoleUserInteraction.class, ToolConfiguration.resolveUserInteraction(false, false));
  }
}
