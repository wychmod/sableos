package com.sableos.core.skill;

/**
 * 按需读取到的「已绑定 Skill 包内」文本参考资料（050）。
 *
 * <p>与 {@link BoundSkillContent} 的分工：{@code BoundSkillContent} 是 {@code SKILL.md} 正文（剥离 frontmatter
 * 后的主说明）， 本记录是包内的任意 <b>文本</b>资源（例如 {@code references/debugging.md}）。两者共用同一套绑定校验：目标必须位于当前 Agent
 * 通过受控相对软链接绑定的那个 Skill 包的真实目录内。
 *
 * <p><b>只带包内相对路径，不带真实绝对路径</b>：绝对路径会在工具结果里回显主机文件系统布局，而模型与审计只需要「哪个 Skill 的哪个资源」。 需要定位真实目录时由调用方按
 * Agent/包自行推导，不进入工具输出。
 *
 * @param skillName 已绑定的 Skill 名（请求时给出、且已通过绑定校验）
 * @param relativePath 包内相对路径（已规范化为 {@code /} 分隔，例如 {@code references/debugging.md}）
 * @param mediaType 文本媒体类型（{@code text/markdown} / {@code text/plain}）——本资源只允许文本，二进制一律拒绝
 * @param content UTF-8 文本内容
 * @param bytes 实际读取到的字节数（与 {@code content} 的 UTF-8 字节数一致；空文件为 0）
 */
public record BoundSkillResource(
    String skillName, String relativePath, String mediaType, String content, int bytes) {}
