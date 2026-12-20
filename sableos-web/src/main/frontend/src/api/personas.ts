import { request } from './client'
import type {
  PersonaInstantiatePayload,
  PersonaInstantiationView,
  PersonaListResponse,
  PersonaQuery,
  PersonaView,
  UpsertPersonaPayload,
} from '../types/api'

const personaPath = (id: string) => `/personas/${encodeURIComponent(id)}`

export function listPersonas(query: PersonaQuery = {}): Promise<PersonaListResponse> {
  const params = new URLSearchParams()
  if (query.source) params.set('source', query.source.toLowerCase())
  if (query.category?.trim()) params.set('category', query.category.trim())
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim())
  const suffix = params.toString()
  return request<PersonaListResponse>(`/personas${suffix ? `?${suffix}` : ''}`, {
    timeoutMs: 15_000,
  })
}

export function getPersona(id: string): Promise<PersonaView> {
  return request<PersonaView>(personaPath(id), { timeoutMs: 15_000 })
}

export function createPersona(payload: UpsertPersonaPayload): Promise<PersonaView> {
  return request<PersonaView>('/personas', {
    method: 'POST',
    body: payload,
    timeoutMs: 30_000,
  })
}

export function updatePersona(
  id: string,
  payload: UpsertPersonaPayload,
): Promise<PersonaView> {
  return request<PersonaView>(personaPath(id), {
    method: 'PUT',
    body: payload,
    timeoutMs: 30_000,
  })
}

export function deletePersona(id: string): Promise<null> {
  return request<null>(personaPath(id), { method: 'DELETE', timeoutMs: 30_000 })
}

export function instantiatePersona(
  id: string,
  payload: PersonaInstantiatePayload,
): Promise<PersonaInstantiationView> {
  return request<PersonaInstantiationView>(`${personaPath(id)}/instantiate`, {
    method: 'POST',
    body: payload,
    timeoutMs: 60_000,
  })
}
