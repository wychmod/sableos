import { request } from './client'
import type {
  KnowledgeBaseView,
  KnowledgeCreatePayload,
  KnowledgeDocumentView,
  KnowledgeGenerationView,
  KnowledgeIngestView,
  KnowledgeSearchView,
} from '../types/api'

const knowledgePath = (kbId: string) => `/knowledge-bases/${encodeURIComponent(kbId)}`

export function listKnowledgeBases(): Promise<KnowledgeBaseView[]> {
  return request<KnowledgeBaseView[]>('/knowledge-bases', { timeoutMs: 15_000 })
}

export function getKnowledgeBase(kbId: string): Promise<KnowledgeBaseView> {
  return request<KnowledgeBaseView>(knowledgePath(kbId), { timeoutMs: 15_000 })
}

export function createKnowledgeBase(payload: KnowledgeCreatePayload): Promise<KnowledgeBaseView> {
  return request<KnowledgeBaseView>('/knowledge-bases', {
    method: 'POST',
    body: payload,
    timeoutMs: 30_000,
  })
}

export function updateKnowledgeBase(
  kbId: string,
  payload: KnowledgeCreatePayload,
): Promise<KnowledgeBaseView> {
  return request<KnowledgeBaseView>(knowledgePath(kbId), {
    method: 'PUT',
    body: payload,
    timeoutMs: 30_000,
  })
}

export function deleteKnowledgeBase(kbId: string): Promise<null> {
  return request<null>(knowledgePath(kbId), { method: 'DELETE', timeoutMs: 30_000 })
}

export function listKnowledgeDocuments(kbId: string): Promise<KnowledgeDocumentView[]> {
  return request<KnowledgeDocumentView[]>(`${knowledgePath(kbId)}/documents`, {
    timeoutMs: 15_000,
  })
}

export function uploadKnowledgeDocument(
  kbId: string,
  file: File,
): Promise<KnowledgeIngestView> {
  const form = new FormData()
  form.append('file', file, file.name)
  return request<KnowledgeIngestView>(`${knowledgePath(kbId)}/documents`, {
    method: 'POST',
    form,
    timeoutMs: 120_000,
  })
}

export function deleteKnowledgeDocument(kbId: string, documentId: string): Promise<null> {
  return request<null>(
    `${knowledgePath(kbId)}/documents/${encodeURIComponent(documentId)}`,
    { method: 'DELETE', timeoutMs: 60_000 },
  )
}

export function rebuildKnowledgeBase(kbId: string): Promise<KnowledgeGenerationView> {
  return request<KnowledgeGenerationView>(`${knowledgePath(kbId)}/rebuild`, {
    method: 'POST',
    timeoutMs: 120_000,
  })
}

export function listKnowledgeGenerations(kbId: string): Promise<KnowledgeGenerationView[]> {
  return request<KnowledgeGenerationView[]>(`${knowledgePath(kbId)}/generations`, {
    timeoutMs: 15_000,
  })
}

export function searchKnowledgeBase(
  kbId: string,
  query: string,
  topK?: number,
): Promise<KnowledgeSearchView> {
  return request<KnowledgeSearchView>(`${knowledgePath(kbId)}/search`, {
    method: 'POST',
    body: { query, topK: topK ?? null },
    timeoutMs: 30_000,
  })
}
