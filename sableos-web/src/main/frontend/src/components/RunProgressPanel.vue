<script setup lang="ts">
import { computed } from 'vue'
import MarkdownMessage from './MarkdownMessage.vue'
import { t } from '../i18n'

export interface ToolProgress {
  toolCallId: string
  toolName: string
  state: 'running' | 'done'
  success: boolean | null
  summary: string
  durationMs: number | null
}

const props = defineProps<{
  text: string
  tools: ToolProgress[]
  status: string
  partial: boolean
  cancelling: boolean
}>()

const emit = defineEmits<{
  cancel: []
}>()

const terminal = computed(() =>
  ['COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED'].includes(props.status),
)

const statusLabel = computed(() => {
  if (props.status === 'COMPLETED') return t('已完成')
  if (props.status === 'FAILED') return t('失败')
  if (props.status === 'TIMED_OUT') return t('超时')
  if (props.status === 'CANCELLED') return t('已取消')
  if (props.status === 'WAITING_INPUT') return t('等待输入')
  if (props.status === 'RUNNING' || props.status === 'ACCEPTED') return t('运行中')
  return t('等待事件')
})
</script>

<template>
  <section class="run-progress" aria-live="polite">
    <header class="run-progress__head">
      <strong>{{ statusLabel }}</strong>
      <span v-if="partial" class="run-progress__partial">{{ t('输出未完成') }}</span>
      <button
        type="button"
        class="btn btn--secondary btn--sm"
        :disabled="terminal || cancelling"
        @click="emit('cancel')"
      >
        {{ cancelling ? t('正在取消') : t('取消') }}
      </button>
    </header>
    <div v-if="text" class="run-progress__text">
      <MarkdownMessage :text="text" />
    </div>
    <ul v-if="tools.length > 0" class="run-progress__tools">
      <li v-for="tool in tools" :key="tool.toolCallId">
        <span class="mono">{{ tool.toolName }}</span>
        <span>{{ tool.state === 'running' ? t('执行中') : tool.success ? t('执行成功') : t('执行失败') }}</span>
        <span v-if="tool.durationMs !== null">{{ tool.durationMs }} ms</span>
        <span v-if="tool.summary">{{ tool.summary }}</span>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.run-progress {
  margin: 0 0 12px;
  padding: 12px;
  border: 1px solid var(--line, #d7d2c8);
  border-radius: 12px;
  background: var(--bg-raised, #fff);
}

.run-progress__head {
  display: flex;
  gap: 8px;
  align-items: center;
}

.run-progress__partial {
  color: var(--danger, #9a3412);
}

.run-progress__text {
  margin: 8px 0 0;
}

.run-progress__tools {
  margin: 8px 0 0;
  padding-left: 18px;
}

.run-progress__tools li {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
</style>
