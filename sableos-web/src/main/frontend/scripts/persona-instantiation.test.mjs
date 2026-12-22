import assert from 'node:assert/strict'
import { test } from 'node:test'

import {
  instantiationSignature,
  previewMatches,
} from '../src/utils/personaInstantiation.ts'

const base = {
  personaId: 'code-reviewer',
  agentName: 'alpha',
  providerName: 'mock',
  providerModel: 'mock-model',
  tools: ['read_file'],
  description: 'review',
}

test('预览签名随任一实例化字段变化，旧预览不再匹配', () => {
  const previewSignature = instantiationSignature(base)

  assert.equal(previewMatches(previewSignature, instantiationSignature(base)), true)
  assert.equal(
    previewMatches(previewSignature, instantiationSignature({ ...base, agentName: 'beta' })),
    false,
  )
  assert.equal(
    previewMatches(previewSignature, instantiationSignature({ ...base, providerModel: 'other' })),
    false,
  )
  assert.equal(
    previewMatches(previewSignature, instantiationSignature({ ...base, tools: ['shell'] })),
    false,
  )
  assert.equal(
    previewMatches(previewSignature, instantiationSignature({ ...base, description: 'changed' })),
    false,
  )
})
