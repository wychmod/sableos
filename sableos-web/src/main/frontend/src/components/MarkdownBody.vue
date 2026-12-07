<script setup lang="ts">
import MarkdownInline from './MarkdownInline.vue'
import MarkdownList from './MarkdownList.vue'
import type { BlockToken } from '../utils/markdown'

/**
 * 助手回复的 Markdown 渲染器。
 *
 * <p>输入是 `parseMarkdown` 产出的**块级 token 数组**，本组件只做 token → DOM 的映射；
 * 不解析 HTML、不拼字符串、不使用 `v-html`，所以正文里的任何标记都不会变成可执行节点。
 */
defineProps<{
  blocks: BlockToken[]
}>()
</script>

<template>
  <div class="md-body">
    <template v-for="(block, index) in blocks" :key="index">
      <component
        :is="`h${block.level}`"
        v-if="block.type === 'heading'"
        class="md-heading"
      >
        <MarkdownInline :tokens="block.inlines" />
      </component>

      <p v-else-if="block.type === 'paragraph'" class="md-paragraph">
        <MarkdownInline :tokens="block.inlines" />
      </p>

      <div v-else-if="block.type === 'code'" class="md-code">
        <div v-if="block.lang" class="md-code__lang mono">{{ block.lang }}</div>
        <pre class="md-code__pre"><code class="mono">{{ block.text }}</code></pre>
      </div>

      <MarkdownList v-else-if="block.type === 'list'" :block="block" />

      <blockquote v-else-if="block.type === 'quote'" class="md-quote">
        <p v-for="(paragraph, pi) in block.paragraphs" :key="pi" class="md-paragraph">
          <MarkdownInline :tokens="paragraph" />
        </p>
      </blockquote>

      <div v-else-if="block.type === 'table'" class="md-table-wrap">
        <table class="md-table">
          <thead>
            <tr>
              <th
                v-for="(cell, ci) in block.header"
                :key="ci"
                :style="{ textAlign: block.aligns[ci] ?? 'left' }"
              >
                <MarkdownInline :tokens="cell" />
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(row, ri) in block.rows" :key="ri">
              <td
                v-for="(cell, ci) in row"
                :key="ci"
                :style="{ textAlign: block.aligns[ci] ?? 'left' }"
              >
                <MarkdownInline :tokens="cell" />
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <hr v-else-if="block.type === 'rule'" class="md-rule" />
    </template>
  </div>
</template>

<style scoped>
.md-body {
  color: inherit;
  font-size: inherit;
  line-height: inherit;
  overflow-wrap: anywhere;
}

.md-heading {
  margin: var(--space-4) 0 var(--space-2);
  color: var(--text);
  font-size: var(--fs-16);
  font-weight: 600;
  line-height: var(--lh-24);
}

.md-body > .md-heading:first-child {
  margin-top: 0;
}

.md-paragraph {
  margin: 0 0 var(--space-2);
  white-space: pre-wrap;
}

.md-body > .md-paragraph:last-child {
  margin-bottom: 0;
}

.md-code {
  overflow: hidden;
  margin: var(--space-2) 0;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.md-code__lang {
  padding: 3px 10px;
  border-bottom: 1px solid var(--border-subtle);
  color: var(--text-faint);
  font-size: var(--fs-11);
  letter-spacing: 0.06em;
}

.md-code__pre {
  overflow-x: auto;
  margin: 0;
  padding: var(--space-3);
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  white-space: pre;
  tab-size: 4;
}

.md-quote {
  margin: var(--space-2) 0;
  padding: 2px 0 2px var(--space-3);
  border-left: 2px solid var(--border-strong);
  color: var(--text-secondary);
}

.md-table-wrap {
  overflow-x: auto;
  margin: var(--space-2) 0;
}

.md-table {
  min-width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-13);
}

.md-table th,
.md-table td {
  padding: 6px 10px;
  border: 1px solid var(--border);
  vertical-align: top;
}

.md-table th {
  background: var(--panel-soft);
  color: var(--text);
  font-weight: 600;
}

.md-table td {
  color: var(--text-secondary);
}

.md-rule {
  margin: var(--space-3) 0;
  border: 0;
  border-top: 1px solid var(--border);
}
</style>
