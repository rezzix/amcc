<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { loadRegisters, type Register } from '../registers'
import { useAction } from '../useAction'

interface Row { id: string; code: string; register: string; sex: 'F' | 'M' | null; birthYear: number | null; diagnosisYear: string | null; summary: string | null; toCheck: boolean }

/** Kept while visiting a case, so "back" returns to the same results. */
const saved = JSON.parse(sessionStorage.getItem('records') ?? '{}')
const { busy, error, run } = useAction()
const registers = ref<Register[]>([])
const all = computed(() => registers.value.reduce((n, r) => n + r.count, 0))
const q = ref<string>(saved.q ?? '')
const register = ref<string>(saved.register ?? '')
const check = ref<boolean>(saved.check ?? false)
const items = ref<Row[] | null>(null)
const total = ref(0)
let latest = 0
let timer = 0

async function fetchPage(page: number) {
  const mine = ++latest
  const query = new URLSearchParams({ q: q.value, register: register.value, check: String(check.value), page: String(page) })
  const r = await api<{ items: Row[]; total: number }>('GET', '/admin/records?' + query)
  if (mine !== latest) return // a newer search has started
  items.value = page ? [...items.value!, ...r.items] : r.items
  total.value = r.total
}
async function start() {
  registers.value = (await loadRegisters()).registers
  if (register.value && !registers.value.some((r) => r.id === register.value)) register.value = '' // deleted since
  await fetchPage(0)
}
const load = () => run(start)
const search = async () => {
  error.value = ''
  try { await fetchPage(0) } catch { busy.value = false; await run(() => fetchPage(0)) }
}
const more = () => run(() => fetchPage(Math.ceil(items.value!.length / 50)))
load()
watch([q, register, check], () => {
  sessionStorage.setItem('records', JSON.stringify({ q: q.value, register: register.value, check: check.value }))
  clearTimeout(timer)
  timer = window.setTimeout(search, 250)
})
onBeforeUnmount(() => clearTimeout(timer))
const age = (year: number) => new Date().getFullYear() - year
</script>

<template>
  <div class="bar">
    <h1>{{ $t('records.title') }}</h1>
    <span class="row">
      <RouterLink to="/registres/gerer" class="button quiet">{{ $t('registers.manage') }}</RouterLink>
      <RouterLink to="/registres/importer" class="button quiet">{{ $t('records.import') }}</RouterLink>
      <RouterLink :to="{ path: '/registres/nouveau', query: register ? { registre: register } : {} }" class="button">{{ $t('records.new') }}</RouterLink>
    </span>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <p v-if="!items && !error" class="muted">{{ $t('app.loading') }}</p>
  <div v-if="items && !all" class="card empty"><p>{{ $t('records.empty') }}</p><p class="muted">{{ $t('records.emptyHelp') }}</p></div>
  <template v-else-if="items">
    <div class="chips" role="group" :aria-label="$t('records.register')">
      <button type="button" class="chip" :aria-pressed="!register" @click="register = ''">{{ $t('records.all') }} <small>{{ all }}</small></button>
      <button v-for="r in registers" :key="r.id" type="button" class="chip" :aria-pressed="register === r.id" @click="register = r.id">{{ r.name }} <small>{{ r.count }}</small></button>
    </div>
    <input v-model="q" type="search" :placeholder="$t('records.search')" :aria-label="$t('records.search')" />
    <div class="bar">
      <p class="muted" role="status">{{ $t('records.count', total) }}</p>
      <button type="button" class="chip" :aria-pressed="check" @click="check = !check">{{ $t('records.toCheck') }}</button>
    </div>
    <ul class="list">
      <li v-for="p in items" :key="p.id">
        <RouterLink :to="'/registres/' + p.id" class="card item">
          <span class="code">{{ p.code }}</span>
          <span class="grow">
            <strong>{{ [p.sex && $t('sex.' + p.sex), p.birthYear && $t('list.years', { n: age(p.birthYear) })].filter(Boolean).join(', ') || '—' }}</strong>
            <small class="muted">{{ [p.summary, p.diagnosisYear && $t('records.diagnosed', { year: p.diagnosisYear })].filter(Boolean).join(' · ') }}</small>
          </span>
          <span class="badges"><span v-if="p.toCheck" class="badge MORE_INFO">{{ $t('records.toCheck') }}</span><span v-if="!register" class="badge">{{ p.register }}</span></span>
        </RouterLink>
      </li>
    </ul>
    <button v-if="items.length < total" type="button" class="quiet" :disabled="busy" @click="more">{{ $t('records.more') }}</button>
  </template>
</template>
