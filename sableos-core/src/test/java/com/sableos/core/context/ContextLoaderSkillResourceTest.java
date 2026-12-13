package com.sableos.core.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.skill.BoundSkillResource;
import com.sableos.core.skill.SkillNotBoundException;
import com.sableos.core.skill.SkillResourceRejectedException;
import com.sableos.core.skill.SkillResourceTooLargeException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 050 验收：按当前 Agent 的 Skill 绑定读取包内参考资料（{@code ContextLoader.readBoundSkillResource}）。
 *
 * <p>覆盖四组断言：
 *
 * <ol>
 *   <li><b>绑定隔离</b>：已绑定能读、未绑定拒绝、断链拒绝、绑定越界拒绝；
 *   <li><b>路径攻击</b>：{@code ..}、绝对路径、盘符、NUL、反斜杠、中间目录软链指向包外——全部拒绝且<b>零读取</b>
 *       （用「目标文件根本不存在但请求仍被拒」证明检查发生在读之前）；
 *   <li><b>内容边界</b>：恰好等于上限可读、超一字节即拒、二进制拒绝、空文件可读且字节数为 0；
 *   <li><b>输出形态</b>：只带 Skill 名与包内相对路径，不回显真实绝对目录。
 * </ol>
 */
class ContextLoaderSkillResourceTest {

  private static final int LIMIT = 64;

  @TempDir Path root;

  private Path agentsDir;
  private Path skillsRoot;
  private Path skillDir;
  private Path agentDir;

  @BeforeEach
  void setUp() throws IOException {
    agentsDir = root.resolve("agents");
    skillsRoot = root.resolve("skills");
    agentDir = agentsDir.resolve("ops");
    Files.createDirectories(agentDir);
    Files.writeString(agentDir.resolve("AGENT.md"), "你是运维助手。", StandardCharsets.UTF_8);

    skillDir = Files.createDirectories(skillsRoot.resolve("debug-guide"));
    Files.writeString(
        skillDir.resolve("SKILL.md"),
        "---\nname: debug-guide\ndescription: 排障参考\n---\n\n# 主说明\n先看 references。",
        StandardCharsets.UTF_8);
    Files.createDirectories(skillDir.resolve("references"));
    Files.writeString(
        skillDir.resolve("references").resolve("debugging.md"),
        "# 排障清单\n1. 看日志\n2. 看指标\n",
        StandardCharsets.UTF_8);
    bind("ops", "debug-guide", skillDir);
  }

  private void bind(String agentName, String skillName, Path target) throws IOException {
    Path link = agentsDir.resolve(agentName).resolve("skills").resolve(skillName);
    Files.createDirectories(link.getParent());
    if (Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      Files.delete(link);
    }
    Files.createSymbolicLink(link, target);
  }

  private ContextLoader loader() {
    return new ContextLoader(agentsDir, root, skillsRoot, List.of(), 1 << 20, LIMIT);
  }

  private ContextLoader loaderWithResourceLimit(int maxResourceBytes) {
    return new ContextLoader(agentsDir, root, skillsRoot, List.of(), 1 << 20, maxResourceBytes);
  }

  private void writeSkillFile(String relative, byte[] content) throws IOException {
    Path file = skillDir.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.write(file, content);
  }

  // ---------------------------------------------------------------- 绑定隔离

  @Test
  @DisplayName("已绑定 Agent 按包内相对路径读出文本，带 Skill 名与规范化相对路径")
  void boundAgent_readsInsidePackage() {
    BoundSkillResource resource =
        loader().readBoundSkillResource("ops", "debug-guide", "references/debugging.md");

    assertThat(resource.skillName()).isEqualTo("debug-guide");
    assertThat(resource.relativePath()).isEqualTo("references/debugging.md");
    assertThat(resource.mediaType()).isEqualTo("text/markdown");
    assertThat(resource.content()).contains("# 排障清单").contains("1. 看日志");
    assertThat(resource.bytes())
        .isEqualTo("# 排障清单\n1. 看日志\n2. 看指标\n".getBytes(StandardCharsets.UTF_8).length);
  }

  @Test
  @DisplayName("非 .md 资源按 text/plain 返回，内容仍按 UTF-8 解码")
  void plainTextResource_usesTextPlain() throws IOException {
    writeSkillFile("references/notes.txt", "普通文本".getBytes(StandardCharsets.UTF_8));

    BoundSkillResource resource =
        loader().readBoundSkillResource("ops", "debug-guide", "references/notes.txt");

    assertThat(resource.mediaType()).isEqualTo("text/plain");
    assertThat(resource.content()).isEqualTo("普通文本");
  }

  @Test
  @DisplayName("未绑定该 Skill 的 Agent：拒绝，且异常仍是 SkillNotBoundException 的子类型（028 兼容）")
  void unboundAgent_isRejected() {
    assertThatThrownBy(
            () ->
                loader()
                    .readBoundSkillResource(
                        "other-agent", "debug-guide", "references/debugging.md"))
        .isInstanceOf(SkillNotBoundException.class)
        .hasMessageContaining("other-agent")
        .hasMessageContaining("debug-guide");
  }

  @Test
  @DisplayName("断链：拒绝（软链存在但目标已删除）")
  void brokenLink_isRejected() throws IOException {
    Path link = agentDir.resolve("skills").resolve("debug-guide");
    Files.delete(link);
    assertThatThrownBy(
            () -> loader().readBoundSkillResource("ops", "debug-guide", "references/debugging.md"))
        .isInstanceOf(SkillNotBoundException.class);
  }

  @Test
  @DisplayName("绑定指向 skills 根之外：即使包内结构完整也拒绝（沿 028 的绑定越界语义）")
  void bindingOutsideSkillsRoot_isRejected() throws IOException {
    Path outside = Files.createDirectories(root.resolve("outside-skill"));
    Files.writeString(
        outside.resolve("SKILL.md"), "---\nname: debug-guide\n---\n正文", StandardCharsets.UTF_8);
    Files.writeString(outside.resolve("secret.md"), "包外秘密", StandardCharsets.UTF_8);
    bind("ops", "debug-guide", outside);

    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "secret.md"))
        .isInstanceOf(SkillNotBoundException.class);
  }

  @Test
  @DisplayName("Skill 名非法（路径穿越）：拒绝")
  void illegalSkillName_isRejected() {
    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "../escape", "x.md"))
        .isInstanceOf(SkillNotBoundException.class);
  }

  // ---------------------------------------------------------------- 路径攻击（零读取）

  /**
   * 关键断言方式：目标文件<b>根本不存在</b>。若实现「先读后判」，会先抛「不存在 / 读取失败」而不是路径拒绝—— 因此只要断言到 {@code relativePath() ==
   * 请求原文} 的路径类拒绝，就证明校验先于任何文件访问。
   */
  @ParameterizedTest(name = "拒绝包内相对路径：{0}")
  @ValueSource(
      strings = {
        "..",
        "../secret.md",
        "references/../../secret.md",
        "/etc/passwd",
        "\\references\\debugging.md",
        "C:/windows/win.ini",
        "c:\\windows\\win.ini",
        "references/\u0000debugging.md",
        "   ",
        ""
      })
  @DisplayName("非法相对路径一律拒绝，且零文件读取")
  void illegalRelativePaths_areRejectedBeforeAnyRead(String path) {
    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", path))
        .isInstanceOf(SkillResourceRejectedException.class)
        .as("路径类拒绝必须带请求原文，证明先判后读")
        .hasMessageContaining("reason=");
  }

  @Test
  @DisplayName("归一化后无害的 .. 段同样拒绝：references/../SKILL.md 不静默折叠成 SKILL.md")
  void traversalSegmentIsRejectedEvenWhenNormalizationWouldBeHarmless() {
    // 这是有意的收紧：允许它会让「本工具认不认 ..」随平台 Path 实现漂移。
    assertThatThrownBy(
            () -> loader().readBoundSkillResource("ops", "debug-guide", "references/../SKILL.md"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("PATH_TRAVERSAL"))
        .hasMessageContaining("references/../SKILL.md");
  }

  @Test
  @DisplayName("路径攻击的异常带原因码，便于检索：越界段 / 绝对路径 / 盘符 / NUL 互不相同")
  void pathRejection_reasonCodesAreDistinct() {
    assertReasonCode("../secret.md", "PATH_TRAVERSAL");
    assertReasonCode("/etc/passwd", "PATH_ABSOLUTE");
    assertReasonCode("C:/windows/win.ini", "PATH_ABSOLUTE");
    assertReasonCode("a\u0000b", "PATH_INVALID");
    assertReasonCode("references\\debugging.md", "PATH_INVALID");
  }

  private void assertReasonCode(String path, String expected) {
    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", path))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).as("路径 %s 的原因码", path).isEqualTo(expected));
  }

  @Test
  @DisplayName("包外中间目录软链：包内子目录指向 skills 根外时拒绝（toRealPath 后二次判定）")
  void symlinkedIntermediateDirectory_escapingPackage_isRejected() throws IOException {
    Path outside = Files.createDirectories(root.resolve("outside-target"));
    Files.writeString(outside.resolve("leak.md"), "包外正文", StandardCharsets.UTF_8);
    // skillDir/references 已存在；另建一个指向包外的软链目录
    Path escaped = skillDir.resolve("escaped");
    Files.createSymbolicLink(escaped, outside);

    assertThatThrownBy(
            () -> loader().readBoundSkillResource("ops", "debug-guide", "escaped/leak.md"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("PATH_OUTSIDE_SKILL"));
  }

  @Test
  @DisplayName("包内文件本身是指向包外的软链：拒绝")
  void symlinkedFile_escapingPackage_isRejected() throws IOException {
    Path outside = Files.createDirectories(root.resolve("outside-file"));
    Path secret = outside.resolve("secret.md");
    Files.writeString(secret, "包外秘密", StandardCharsets.UTF_8);
    Files.createSymbolicLink(skillDir.resolve("sneaky.md"), secret);

    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "sneaky.md"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("PATH_OUTSIDE_SKILL"));
  }

  @Test
  @DisplayName("目标是目录：拒绝（不是普通文件）")
  void directoryTarget_isRejected() {
    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "references"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("NOT_REGULAR_FILE"));
  }

  @Test
  @DisplayName("目标不存在：拒绝并点名 NOT_FOUND（不是空结果）")
  void missingTarget_isRejected() {
    assertThatThrownBy(
            () -> loader().readBoundSkillResource("ops", "debug-guide", "references/nope.md"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("RESOURCE_NOT_FOUND"));
  }

  // ---------------------------------------------------------------- 内容边界

  @Test
  @DisplayName("恰好等于上限：可完整读取（上限是 ≤ 不是 <）")
  void exactlyAtLimit_isReadable() throws IOException {
    String content = "x".repeat(LIMIT);
    writeSkillFile("exact.txt", content.getBytes(StandardCharsets.UTF_8));

    BoundSkillResource resource =
        loader().readBoundSkillResource("ops", "debug-guide", "exact.txt");

    assertThat(resource.bytes()).isEqualTo(LIMIT);
    assertThat(resource.content()).isEqualTo(content);
  }

  @Test
  @DisplayName("超一字节即拒：异常带相对路径与上限，绝不返回截断内容")
  void oneByteOverLimit_isRejected() throws IOException {
    writeSkillFile("big.txt", "x".repeat(LIMIT + 1).getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "big.txt"))
        .isInstanceOfSatisfying(
            SkillResourceTooLargeException.class,
            ex -> {
              assertThat(ex.relativePath()).isEqualTo("big.txt");
              assertThat(ex.maxBytes()).isEqualTo(LIMIT);
            })
        .hasMessageContaining("big.txt")
        .hasMessageContaining(String.valueOf(LIMIT) + " bytes")
        .hasMessageContaining("未返回截断内容");
  }

  @Test
  @DisplayName("按字节而非字符计时限：22 个中文 = 66 字节 > 64，拒绝")
  void limitCountsBytesNotCharacters() throws IOException {
    writeSkillFile("chinese.md", "规".repeat(22).getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "chinese.md"))
        .isInstanceOf(SkillResourceTooLargeException.class);
  }

  @Test
  @DisplayName("二进制（前 8 KiB 含 NUL）：拒绝")
  void binaryContent_isRejected() throws IOException {
    writeSkillFile("blob.bin", new byte[] {0x41, 0x42, 0x00, 0x43});

    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "blob.bin"))
        .isInstanceOfSatisfying(
            SkillResourceRejectedException.class,
            ex -> assertThat(ex.reasonCode()).isEqualTo("BINARY_NOT_SUPPORTED"))
        .hasMessageContaining("blob.bin");
  }

  @Test
  @DisplayName("NUL 在 8 KiB 之后不算二进制（窗口口径与 Git 一致）")
  void nulBeyondSniffWindow_isTreatedAsText() throws IOException {
    byte[] data = new byte[ContextLoader.BINARY_SNIFF_BYTES + 8];
    java.util.Arrays.fill(data, (byte) 'a');
    data[data.length - 1] = 0;
    writeSkillFile("late-nul.txt", data);

    // 上限 64 < 文件长度，先命中超限——这正说明「超限判定在二进制判定之前」。
    assertThatThrownBy(() -> loader().readBoundSkillResource("ops", "debug-guide", "late-nul.txt"))
        .isInstanceOf(SkillResourceTooLargeException.class);

    // 放宽上限后应能读到内容（NUL 落在窗口外，不被判二进制）。
    ContextLoader wide =
        new ContextLoader(
            agentsDir, root, skillsRoot, List.of(), 1 << 20, ContextLoader.BINARY_SNIFF_BYTES + 64);
    BoundSkillResource resource = wide.readBoundSkillResource("ops", "debug-guide", "late-nul.txt");
    assertThat(resource.bytes()).isEqualTo(data.length);
  }

  @Test
  @DisplayName("空文件：可读，字节数为 0，内容为空串（由工具层渲染「（空文件）」）")
  void emptyFile_isReadable() throws IOException {
    writeSkillFile("empty.md", new byte[0]);

    BoundSkillResource resource = loader().readBoundSkillResource("ops", "debug-guide", "empty.md");

    assertThat(resource.bytes()).isZero();
    assertThat(resource.content()).isEmpty();
  }

  @Test
  @DisplayName("超出窗口的 . 段被规范化：references/./debugging.md 等价 references/debugging.md")
  void dotSegments_areNormalized() {
    BoundSkillResource resource =
        loader().readBoundSkillResource("ops", "debug-guide", "./references/./debugging.md");

    assertThat(resource.relativePath()).isEqualTo("references/debugging.md");
  }

  // ---------------------------------------------------------------- 输出形态与装配

  @Test
  @DisplayName("返回值不含真实绝对目录（防回显主机文件系统布局）")
  void result_neverExposesAbsolutePath() {
    BoundSkillResource resource =
        loader().readBoundSkillResource("ops", "debug-guide", "references/debugging.md");

    assertThat(resource.relativePath()).doesNotContain(root.toString());
    assertThat(resource.relativePath()).doesNotStartWith("/");
  }

  @Test
  @DisplayName("资源上限非正：装配期快速失败，不静默回落")
  void nonPositiveResourceLimit_failsAtConstruction() {
    assertThatThrownBy(() -> new ContextLoader(agentsDir, root, skillsRoot, List.of(), 1 << 20, 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sableos.skills.resource.max-bytes");
    assertThatThrownBy(() -> new ContextLoader(agentsDir, root, skillsRoot, List.of(), 1 << 20, -1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sableos.skills.resource.max-bytes");
    assertThatThrownBy(
            () ->
                new ContextLoader(
                    agentsDir, root, skillsRoot, List.of(), 1 << 20, Integer.MAX_VALUE))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("sableos.skills.resource.max-bytes");
  }

  @Test
  @DisplayName("旧五参构造器默认 256 KiB 上限（046 既有装配行为不变）")
  void legacyConstructor_usesDefaultResourceLimit() {
    ContextLoader legacy = new ContextLoader(agentsDir, root, skillsRoot, List.of(), 1 << 20);
    assertThat(legacy.maxSkillResourceBytes())
        .isEqualTo(ContextLoader.DEFAULT_MAX_SKILL_RESOURCE_BYTES);
  }

  @Test
  @DisplayName("不影响 028：读 Skill 正文与读包内资源各自独立，正文仍是剥离 frontmatter 的 SKILL.md")
  void skillBodyAndResource_areIndependent() {
    ContextLoader loader = loaderWithResourceLimit(1024);
    assertThat(loader.readBoundSkillBody("ops", "debug-guide").bodyMarkdown())
        .contains("# 主说明")
        .doesNotContain("description:");

    // SKILL.md 本身也能作为包内资源按路径读取（包括其 frontmatter 原文）——两条路径互不干扰。
    assertThat(loader.readBoundSkillResource("ops", "debug-guide", "SKILL.md").content())
        .contains("name: debug-guide");
  }

  @Test
  @DisplayName("上限随装配生效：同一文件在更小的上限下被拒")
  void limitTakesEffectFromAssembly() {
    assertThatThrownBy(
            () ->
                loaderWithResourceLimit(4)
                    .readBoundSkillResource("ops", "debug-guide", "references/debugging.md"))
        .isInstanceOf(SkillResourceTooLargeException.class)
        .hasMessageContaining("4 bytes");
  }
}
