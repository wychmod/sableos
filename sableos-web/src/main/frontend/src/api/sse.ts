import { API_BASE, ApiError, bearerToken } from './client'
import type { ApiEnvelope, RunEvent } from '../types/api'

export interface LiveRunHandlers {
  onEvent: (event: RunEvent) => void
}

/** 用 fetch 读取 POST/GET 的 SSE。未知非终态事件交给调用方自行跳过。 */
export async function readEventStream(
  path: string,
  init: { method: 'GET' | 'POST'; body?: unknown; signal?: AbortSignal },
  handlers: LiveRunHandlers,
): Promise<void> {
  const headers: Record<string, string> = {
    Accept: 'text/event-stream',
    ...authHeader(),
  }
  if (init.body !== undefined) {
    headers['Content-Type'] = 'application/json'
  }
  const response = await fetch(`${API_BASE}${path}`, {
    method: init.method,
    headers,
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
    credentials: 'same-origin',
    signal: init.signal,
  })
  if (!response.ok) {
    throw await errorFrom(response)
  }
  if (!response.body) {
    throw new ApiError('响应没有事件流', { httpStatus: response.status })
  }
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  while (true) {
    const chunk = await reader.read()
    if (chunk.done) {
      break
    }
    buffer += decoder.decode(chunk.value, { stream: true })
    buffer = buffer.replace(/\r\n/g, '\n')
    let split = buffer.indexOf('\n\n')
    while (split >= 0) {
      const frame = buffer.slice(0, split)
      buffer = buffer.slice(split + 2)
      const event = parseFrame(frame)
      if (event) {
        handlers.onEvent(event)
      }
      split = buffer.indexOf('\n\n')
    }
  }
}

function authHeader(): Record<string, string> {
  const token = bearerToken()
  return token.length > 0 ? { Authorization: `Bearer ${token}` } : {}
}

async function errorFrom(response: Response): Promise<ApiError> {
  const raw = await response.text()
  try {
    const payload = JSON.parse(raw) as ApiEnvelope<unknown>
    return new ApiError(payload.message || '请求失败', {
      httpStatus: response.status,
      code: payload.code,
      traceId: payload.traceId,
    })
  } catch {
    return new ApiError(raw || '请求失败', { httpStatus: response.status })
  }
}

function parseFrame(frame: string): RunEvent | null {
  const data = frame
    .split('\n')
    .filter((line) => line.startsWith('data:'))
    .map((line) => line.slice(5).trimStart())
    .join('\n')
  if (!data) {
    return null
  }
  const parsed = JSON.parse(data) as RunEvent
  if (!parsed || typeof parsed.type !== 'string') {
    return null
  }
  return parsed
}
