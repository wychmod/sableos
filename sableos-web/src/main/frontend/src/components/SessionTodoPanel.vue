<script setup lang="ts">
import { computed } from 'vue'
import AppIcon from './AppIcon.vue'
import EmptyState from './EmptyState.vue'
import ErrorState from './ErrorState.vue'
import SkeletonBlock from './SkeletonBlock.vue'
import { t } from '../i18n'
import type { ApiError } from '../api/client'
import type { TodoItemView } from '../types/api'

/**
 * 会话任务清单面板（036 US1，FR-001 / FR-003）。
 *
 * <p>纯展示：加载、清空与刷新时机全部由 {@code SessionsPage} 掌握，这里不发起请求，
 * 避免「切换会话时旧请求的响应覆盖新会话」这类竞态在组件内再次发生。
 *
 * <p>状态取值来自后端 {@code SessionTodoItem}（小写三值）。未知取值不崩、不隐藏，
 * 按中性徽标原样显示，方便后端新增状态时前端先看得见。
 */
const props = defineProps<{
  items: TodoItemView[]
  loading: boolean
  error: ApiError | null
}>()

const emit = defineEmits<{
  retry: []
  inspect: []
}>()

const hasItems = computed(() => props.items.length > 0)
const completedCount = computed(
  () => props.items.filter((item) => item.status === 'completed').length,
)

const progressText = computed(() =>
  t('已完成 {done}/{total}', { done: completedCount.value, total: props.items.length }),
)

/** 参数按 string 收：后端将来新增状态时不至于让页面崩溃或隐藏该行。 */
function statusLabel(status: string): string {
  if (status === 'completed') return t('已完成')
  if (status === 'in_progress') return t('进行中')
  if (status === 'pending') return t('待办')
  // 前端还没认的取值原样显示，不伪装成已知状态。
  return status
}

function statusTone(status: string): 'success' | 'accent' | 'neutral' {
  if (status === 'completed') return 'success'
  if (status === 'in_progress') return 'accent'
  return 'neutral'
}
</script>

<template>
  <section class="panel todo-panel" :aria-label="t('任务清单')">
    <header class="panel__head todo-panel__head">
      <div class="panel__title-group">
        <span class="eyebrow">Plan &amp; progress</span>
        <h2 class="panel__title">{{ t('任务清单') }}</h2>
        <span v-if="hasItems" class="panel__meta">{{ progressText }}</span>
        <span v-else-if="!loading && !error" class="panel__meta">
          {{ t('Agent 尚未为当前会话写入计划。') }}
        </span>
      </div>
      <div class="button-row">
        <span v-if="hasItems" class="todo-panel__count mono">
          {{ t('{count} 项', { count: items.length }) }}
        </span>
        <button
          type="button"
          class="icon-button"
          :aria-label="t('刷新任务清单')"
          :title="t('刷新任务清单')"
          :disabled="loading"
          @click="emit('retry')"
        >
          <AppIcon name="refresh" size="14" />
        </button>
      </div>
    </header>

    <div v-if="loading" class="todo-panel__loading" :aria-label="t('任务清单加载中')">
      <SkeletonBlock v-for="index in 3" :key="index" width="100%" height="26px" />
    </div>

    <div v-else-if="error" class="todo-panel__error">
      <ErrorState
        :title="t('无法加载任务清单')"
        :error="error"
        @retry="emit('retry')"
        @inspect="emit('inspect')"
      />
    </div>

    <EmptyState
      v-else-if="!hasItems"
      :title="t('还没有任务清单')"
      :description="t('Agent 为复杂任务写出计划后，这里会按顺序显示每一项与完成情况。')"
      icon="terminal"
    />

    <ol v-else class="todo-list">
      <li
        v-for="(item, index) in items"
        :key="`${index}-${item.content}`"
        class="todo-item"
        :class="`todo-item--${item.status}`"
      >
        <span class="todo-item__mark mono" aria-hidden="true">
          {{ item.status === 'completed' ? 'x' : item.status === 'in_progress' ? '~' : ' ' }}
        </span>
        <div class="todo-item__body">
          <p class="todo-item__content">{{ item.content }}</p>
          <p
            v-if="item.status === 'in_progress' && item.activeForm && item.activeForm.trim().length > 0"
            class="todo-item__active-form"
          >
            <AppIcon name="pulse" size="12" />
            {{ t('进行中：{text}', { text: item.activeForm }) }}
          </p>
        </div>
        <span class="todo-item__status" :class="`todo-item__status--${statusTone(item.status)}`">
          {{ statusLabel(item.status) }}
        </span>
      </li>
    </ol>
  </section>
</template>

<style scoped>
.todo-panel {
  margin: var(--space-4) var(--space-5) 0;
}

.todo-panel__head {
  align-items: flex-start;
}

.todo-panel__count {
  color: var(--text-faint);
  font-size: 10px;
  white-space: nowrap;
}

.todo-panel__loading {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4) var(--space-5);
}

.todo-panel__error {
  padding: 0;
}

.todo-panel__error :deep(.error-state) {
  min-height: 180px;
  padding: var(--space-6) var(--space-5);
}

.todo-panel :deep(.empty-state) {
  min-height: 160px;
  padding: var(--space-6) var(--space-5);
}

.todo-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 0;
  padding: var(--space-3) var(--space-5) var(--space-4);
  list-style: none;
}

.todo-item {
  display: grid;
  align-items: start;
  grid-template-columns: 18px minmax(0, 1fr) auto;
  gap: var(--space-3);
  padding: 7px 0;
  border-bottom: 1px solid var(--border-subtle);
}

.todo-item:last-child {
  border-bottom: 0;
}

.todo-item__mark {
  display: grid;
  width: 16px;
  height: 16px;
  margin-top: 1px;
  border: 1px solid var(--border-strong);
  border-radius: 3px;
  background: #080808;
  color: var(--text-faint);
  font-size: 10px;
  line-height: 1;
  place-items: center;
}

.todo-item--in_progress .todo-item__mark {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.todo-item--completed .todo-item__mark {
  border-color: rgba(34, 197, 94, 0.32);
  background: var(--success-soft);
  color: #86efac;
}

.todo-item__body {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}

.todo-item__content {
  color: var(--text);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
}

.todo-item--completed .todo-item__content {
  color: var(--text-muted);
  text-decoration: line-through;
  text-decoration-color: var(--border-strong);
}

.todo-item__active-form {
  display: flex;
  align-items: flex-start;
  gap: 5px;
  color: var(--accent);
  font-size: var(--fs-11);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.todo-item__active-form :deep(svg) {
  margin-top: 3px;
  flex: 0 0 auto;
}

.todo-item__status {
  padding: 1px 7px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #090909;
  color: var(--text-secondary);
  font-size: var(--fs-11);
  font-weight: 550;
  line-height: var(--lh-16);
  white-space: nowrap;
}

.todo-item__status--success {
  border-color: rgba(34, 197, 94, 0.32);
  background: var(--success-soft);
  color: #86efac;
}

.todo-item__status--accent {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

@media (max-width: 767px) {
  .todo-panel {
    margin-right: var(--space-4);
    margin-left: var(--space-4);
  }

  .todo-list {
    padding-right: 0;
    padding-left: 0;
  }
}
</style>
