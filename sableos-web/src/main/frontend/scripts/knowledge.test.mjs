/**
 * 063 知识库前端回归：容量格式化、状态色调、409 保护解析、文案完整性与零 v-html。
 *
 * <p>沿用仓库的 Node 原生测试：纯函数直接导入 `.ts`，页面/API 源码用文本断言。
 */
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { test } from 'node:test'

import {
  boundAgentsFromError,
  formatBytes,
  formatLineRange,
  generationTone,
  isKnowledgeBaseInUse,
  knowledgeStatusTone,
} from '../src/utils/knowledge.ts'
import { en } from '../src/i18n/messages/en.ts'
import { zh } from '../src/i18n/messages/zh.ts'

const here = dirname(fileURLToPath(import.meta.url))
const frontendRoot = resolve(here, '..')

test('容量按二进制单位格式化，非法值回落 0 B', () => {
  assert.equal(formatBytes(0), '0 B')
  assert.equal(formatBytes(null), '0 B')
  assert.equal(formatBytes(-1), '0 B')
  assert.equal(formatBytes(18), '18 B')
  assert.equal(formatBytes(1024), '1 KiB')
  assert.equal(formatBytes(1536), '1.5 KiB')
  assert.equal(formatBytes(5 * 1024 * 1024), '5 MiB')
})

test('索引代与文档状态映射到固定徽标色调', () => {
  assert.equal(generationTone('ACTIVE'), 'success')
  assert.equal(generationTone('BUILDING'), 'warning')
  assert.equal(generationTone('READY'), 'warning')
  assert.equal(generationTone('FAILED'), 'failure')
  assert.equal(generationTone('RETIRED'), 'neutral')
  assert.equal(generationTone('unknown'), 'neutral')
  assert.equal(knowledgeStatusTone('INDEXED'), 'success')
  assert.equal(knowledgeStatusTone('INDEXING'), 'warning')
  assert.equal(knowledgeStatusTone('FAILED'), 'failure')
})

test('409 KNOWLEDGE_BASE_IN_USE 才被识别为删除保护', () => {
  const inUse = {
    httpStatus: 409,
    data: { errorCode: 'KNOWLEDGE_BASE_IN_USE', kbId: 'kb_eng', boundAgents: ['eng-agent', 'review-agent', 7] },
  }
  assert.equal(isKnowledgeBaseInUse(inUse), true)
  assert.deepEqual(boundAgentsFromError(inUse), ['eng-agent', 'review-agent'])

  assert.equal(isKnowledgeBaseInUse({ httpStatus: 409, data: { errorCode: 'OTHER' } }), false)
  assert.equal(isKnowledgeBaseInUse({ httpStatus: 400, data: { errorCode: 'KNOWLEDGE_BASE_IN_USE' } }), false)
  assert.equal(isKnowledgeBaseInUse(null), false)
  assert.deepEqual(boundAgentsFromError(null), [])
  assert.deepEqual(boundAgentsFromError({ httpStatus: 409, data: { errorCode: 'KNOWLEDGE_BASE_IN_USE' } }), [])
})

test('命中行区间保持后端 1-based 语义', () => {
  assert.equal(formatLineRange({ startLine: 12, endLine: 18 }), '12-18')
})

test('KnowledgePage 的所有 t() 键在 en / zh 中都存在', () => {
  const page = readFileSync(resolve(frontendRoot, 'src/pages/KnowledgePage.vue'), 'utf8')
  const keys = new Set([...page.matchAll(/t\('([^']+)'/g)].map((match) => match[1]))
  assert.ok(keys.size > 40, '应提取到知识库页面的文案键')
  for (const key of keys) {
    assert.ok(key in en, `en.ts 缺少知识库文案：${key}`)
    assert.ok(key in zh, `zh.ts 缺少知识库文案：${key}`)
  }
})

test('新增前端源码不含 v-html', () => {
  for (const relative of ['src/pages/KnowledgePage.vue', 'src/api/knowledge.ts']) {
    const source = readFileSync(resolve(frontendRoot, relative), 'utf8')
    assert.equal(source.includes('v-html'), false, `${relative} 不得使用 v-html`)
  }
})
