import assert from 'node:assert/strict'
import { test } from 'node:test'

import { mergeRecommendedSettings } from '../src/utils/personaSettings.ts'

test('编辑无关字段时保留未暴露的 max_history_turns、top_p 与自定义键', () => {
  const original = {
    max_iterations: 8,
    max_history_turns: 12,
    top_p: 0.9,
    extension: { mode: 'strict' },
  }

  const merged = mergeRecommendedSettings(original, {
    max_iterations: 10,
    temperature: 0.2,
  })

  assert.deepEqual(merged, {
    max_iterations: 10,
    max_history_turns: 12,
    top_p: 0.9,
    extension: { mode: 'strict' },
    temperature: 0.2,
  })
  assert.deepEqual(original, {
    max_iterations: 8,
    max_history_turns: 12,
    top_p: 0.9,
    extension: { mode: 'strict' },
  })
})

test('显式清空表单托管的键只删除该键，其余设置不动', () => {
  const merged = mergeRecommendedSettings(
    { max_iterations: 8, max_history_turns: 12, top_p: 0.9 },
    { max_iterations: null, max_history_turns: 20 },
  )

  assert.deepEqual(merged, { max_history_turns: 20, top_p: 0.9 })
})
