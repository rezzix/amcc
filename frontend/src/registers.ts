import { api } from './api'

export interface Field { id: string; label: string; choices: string; section: string }
export interface Register { id: string; name: string; prefix: string; count: number; next: number; fields: Field[] }
export interface Attribute { id: string; label: string; choices: string }

export const loadRegisters = () => api<{ registers: Register[]; attributes: Attribute[] }>('GET', '/admin/registers')
export const choices = (f: { choices: string }) => f.choices.split(';').map((c) => c.trim()).filter(Boolean)

/** Groups fields by section, in the order in which the sections first appear. */
export function sections<T extends Field>(fields: T[]): { title: string; fields: T[] }[] {
  const out = new Map<string, T[]>()
  for (const f of fields) out.set(f.section, [...(out.get(f.section) ?? []), f])
  return [...out].map(([title, list]) => ({ title, fields: list }))
}
