import { reactive } from 'vue'

export interface User { id: string; email: string; displayName: string; role: 'ADMIN' | 'COLLEAGUE' }
export type Status = 'DRAFT' | 'SUBMITTED' | 'MORE_INFO' | 'ANSWERED' | 'CLOSED'
export type Priority = 'LOW' | 'NORMAL' | 'HIGH'
export interface Field { key: string; label: string; type: 'text' | 'textarea' | 'checks'; hint: string; options: string[]; required: boolean }
export interface Form { sections: { title: string; fields: Field[] }[]; code: string; responseTime: string; /** why sending is blocked, or empty */ full: string }
export interface Item { id: string; ownerName: string; code: string; status: Status; priority: Priority; ageYears: number | null; sex: string | null; reason: string; unread: boolean; createdAt: string; submittedAt: string | null }
export interface Ai { status: 'PENDING' | 'DONE' | 'FAILED'; content: string | null; model: string | null }
export interface CaseFile { id: string; contentType: string; size: number }
export interface Case extends Omit<Item, 'unread'> {
  question: string; clinical: Record<string, string>; answer: string | null; answerDraft: string | null; answeredAt: string | null
  messages: { id: string; author: string; mine: boolean; body: string; createdAt: string }[]; files: CaseFile[]; ai: Ai | null
}

export const session = reactive<{ user: User | null; ready: boolean }>({ user: null, ready: false })

/** message is already user-friendly text from the server; empty when there is none. */
export class ApiError extends Error {
  constructor(public status: number, message: string) { super(message) }
}

let onExpired = () => {}
export const setExpiredHandler = (f: () => void) => { onExpired = f }

export async function api<T = void>(method: string, url: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {}
  const csrf = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]*)/)?.[1]
  if (csrf) headers['X-XSRF-TOKEN'] = decodeURIComponent(csrf)
  const isForm = body instanceof FormData
  if (body !== undefined && !isForm) headers['Content-Type'] = 'application/json'
  let res: Response
  try {
    res = await fetch('/api' + url, { method, headers, body: body === undefined ? undefined : isForm ? body : JSON.stringify(body) })
  } catch {
    throw new ApiError(0, '')
  }
  const text = await res.text()
  let data: any = null
  try { data = text ? JSON.parse(text) : null } catch { /* not JSON */ }
  if (!res.ok) {
    if (res.status === 401 && !url.startsWith('/auth/')) { session.user = null; onExpired() }
    throw new ApiError(res.status, data?.message ?? '')
  }
  return data as T
}

export async function loadSession() {
  session.user = (await api<{ user: User | null }>('GET', '/auth/me')).user
  session.ready = true
}
