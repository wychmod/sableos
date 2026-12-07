<script setup lang="ts">
import type { InlineToken } from '../utils/markdown'

/**
 * 行内 token 渲染器。
 *
 * <p>所有正文都走插值（`{{ }}`），从不拼接 HTML 字符串，也不使用 `v-html`，
 * 因此正文里的 `<script>` / `<img onerror>` 只会作为文字出现。
 * 组件按文件名自我递归，用来处理 `**粗体 *斜体* **` 这类嵌套。
 */
defineOptions({ name: 'MarkdownInline' })

defineProps<{
  tokens: InlineToken[]
}>()
</script>

<template>
  <template v-for="(token, index) in tokens" :key="index">
    <span v-if="token.type === 'text'">{{ token.text }}</span>
    <code v-else-if="token.type === 'code'" class="md-inline-code mono">{{ token.text }}</code>
    <strong v-else-if="token.type === 'strong'">
      <MarkdownInline :tokens="token.children" />
    </strong>
    <em v-else-if="token.type === 'em'">
      <MarkdownInline :tokens="token.children" />
    </em>
    <a
      v-else-if="token.type === 'link'"
      class="md-link"
      :href="token.href"
      target="_blank"
      rel="noopener noreferrer"
    >
      <MarkdownInline :tokens="token.children" />
    </a>
  </template>
</template>

<style scoped>
.md-inline-code {
  padding: 1px 5px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--panel-soft);
  color: var(--text);
  font-size: 0.92em;
}

.md-link {
  color: var(--accent);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.md-link:hover {
  color: var(--accent-hover);
}
</style>
