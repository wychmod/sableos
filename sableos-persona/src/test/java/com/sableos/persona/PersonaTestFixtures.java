package com.sableos.persona;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

/** 062 单测共用的人格样例与摘要助手。 */
final class PersonaTestFixtures {

  private PersonaTestFixtures() {}

  static PersonaDraft draft(String id) {
    return new PersonaDraft(
        id,
        "团队人格 " + id,
        "team",
        "用于测试的自定义人格",
        List.of("team", "review"),
        1,
        List.of("read_file"),
        Map.of("max_iterations", 8, "temperature", 0.2),
        "# 角色职责\n\n按团队规范完成只读审查。");
  }

  static String markdown(String id) {
    return markdown(id, "团队人格 " + id, "team", "用于测试的自定义人格", "# 角色职责\n\n按团队规范完成只读审查。");
  }

  static String markdown(String id, String name, String category, String summary, String body) {
    return """
        ---
        id: %s
        name: %s
        category: %s
        summary: %s
        tags: [team, review]
        version: 1
        recommended_tools: [read_file]
        recommended_settings:
          max_iterations: 8
          temperature: 0.2
        ---

        %s
        """
            .formatted(id, name, category, summary, body)
            .strip()
        + "\n";
  }

  static String sha256(Path file) throws IOException {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
      StringBuilder text = new StringBuilder(digest.length * 2);
      for (byte value : digest) {
        text.append(Character.forDigit((value >> 4) & 0xF, 16));
        text.append(Character.forDigit(value & 0xF, 16));
      }
      return text.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String utf8(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }
}
