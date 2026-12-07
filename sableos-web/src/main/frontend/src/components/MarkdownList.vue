<script setup lang="ts">
import MarkdownInline from './MarkdownInline.vue'
import type { ListBlock } from '../utils/markdown'

/**
 * 列表渲染器（自递归）。
 *
 * <p>列表 token 本身就是树结构，交给组件递归既能支持嵌套，也不必在解析器里拼任何
 * HTML；`ordered` 决定用 `ol` 还是 `ul`，`start` 保留源文里的起始序号。
 */
defineOptions({ name: 'MarkdownList' })

defineProps<{
  block: ListBlock
}>()
</script>

<template>
  <component
    :is="block.ordered ? 'ol' : 'ul'"
    class="md-list"
    :start="block.ordered ? block.start : undefined"
  >
    <li v-for="(item, index) in block.items" :key="index" class="md-list__item">
      <MarkdownInline :tokens="item.inlines" />
      <MarkdownList v-for="(child, ci) in item.children" :key="ci" :block="child" />
    </li>
  </component>
</template>

<style scoped>
.md-list {
  margin: 0 0 var(--space-2);
  padding-left: var(--space-5);
}

.md-list .md-list {
  margin: var(--space-1) 0 0;
}

.md-list__item {
  margin: 0 0 2px;
  white-space: pre-wrap;
}

.md-list__item:last-child {
  margin-bottom: 0;
}
</style>
