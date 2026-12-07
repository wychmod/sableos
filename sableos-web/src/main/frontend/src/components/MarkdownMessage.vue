<script setup lang="ts">
import { computed } from 'vue'
import MarkdownBody from './MarkdownBody.vue'
import { parseMarkdown } from '../utils/markdown'

/**
 * 一段 Markdown 正文（助手回复 / 流式文本）的入口组件。
 *
 * <p>`blocks` 用 `computed` 做了每实例缓存：同一段正文只在内容真正变化时重新解析，
 * 流式增量按 Vue 的渲染批次合并，不会出现「每个 delta 解析一次全量正文」的放大。
 * 解析是纯函数、永不抛异常，所以收到半个代码围栏时只会把剩余内容当代码块显示。
 */
const props = defineProps<{
  text: string
}>()

const blocks = computed(() => parseMarkdown(props.text))
</script>

<template>
  <MarkdownBody :blocks="blocks" />
</template>
