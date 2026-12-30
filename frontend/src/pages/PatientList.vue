<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { useAction } from '../useAction'

interface Row { id: string; code: string; disease: string; sex: 'F' | 'M' | null; birthYear: number | null; diagnosisYear: string | null; location: string | null; toCheck: boolean }

/** Kept while visiting a record, so "back" returns to the same results. */
const saved = JSON.parse(sessionStorage.getItem('patients') ?? '{}')
const diseases = ['CROHN', 'RCH', 'CI', 'COELIAC', 'PLUMMER_VINSON', 'MEGAESOPHAGUS', 'STENOSIS', 'ENDOSCOPY', 'OTHER']
const { busy, error, run } = useAction()
const q = ref<string>(saved.q ?? '')
const disease = ref<string>(saved.disease ?? '')
const check = ref<boolean>(saved.check ?? false)
const items = ref<Row[] | null>(null)
const total = ref(0)
const empty = ref(false)
let latest = 0
let timer = 0

async function fetchPage(page: number) {
  const mine = ++latest
  const query = new URLSearchParams({ q: q.value, disease: disease.value, check: String(check.value), page: String(page) })
  const r = await api<{ items: Row[]; total: number }>('GET', '/admin/patients?' + query)
  if (mine !== latest) return // a newer search has started
  items.value = page ? [...items.value!, ...r.items] : r.items
  total.value = r.total
  empty.value = !r.total && !q.value && !disease.value && !check.value
}
const load = async () => {
  error.value = ''
  try { await fetchPage(0) } catch { busy.value = false; await run(() => fetchPage(0)) }
}
const more = () => run(() => fetchPage(Math.ceil(items.value!.length / 50)))
load()
watch([q, disease, check], () => {
  sessionStorage.setItem('patients', JSON.stringify({ q: q.value, disease: disease.value, check: check.value }))
  clearTimeout(timer)
  timer = window.setTimeout(load, 250)
})
onBeforeUnmount(() => clearTimeout(timer))
const age = (year: number) => new Date().getFullYear() - year
</script>

<template>
  <div class="bar">
    <h1>{{ $t('patients.title') }}</h1>
    <span class="row">
      <RouterLink to="/patients/importer" class="button quiet">{{ $t('patients.import') }}</RouterLink>
      <RouterLink to="/patients/nouveau" class="button">{{ $t('patients.new') }}</RouterLink>
    </span>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <p v-if="!items && !error" class="muted">{{ $t('app.loading') }}</p>
  <div v-if="items && empty" class="card empty"><p>{{ $t('patients.empty') }}</p><p class="muted">{{ $t('patients.emptyHelp') }}</p></div>
  <template v-else-if="items">
    <input v-model="q" type="search" :placeholder="$t('patients.search')" :aria-label="$t('patients.search')" />
    <div class="row">
      <select v-model="disease" class="grow" :aria-label="$t('patients.register')">
        <option value="">{{ $t('patients.allRegisters') }}</option>
        <option v-for="d in diseases" :key="d" :value="d">{{ $t('disease.' + d) }}</option>
      </select>
      <button type="button" class="chip" :aria-pressed="check" @click="check = !check">{{ $t('patients.toCheck') }}</button>
    </div>
    <p class="muted" role="status">{{ $t('patients.count', total) }}</p>
    <ul class="list">
      <li v-for="p in items" :key="p.id">
        <RouterLink :to="'/patients/' + p.id" class="card item">
          <span class="code">{{ p.code }}</span>
          <span class="grow">
            <strong>{{ [p.sex && $t('sex.' + p.sex), p.birthYear && $t('list.years', { n: age(p.birthYear) })].filter(Boolean).join(', ') || '—' }}</strong>
            <small class="muted">{{ [p.location, p.diagnosisYear && $t('patients.diagnosed', { year: p.diagnosisYear })].filter(Boolean).join(' · ') }}</small>
          </span>
          <span class="badges"><span v-if="p.toCheck" class="badge MORE_INFO">{{ $t('patients.toCheck') }}</span><span class="badge">{{ $t('disease.' + p.disease) }}</span></span>
        </RouterLink>
      </li>
    </ul>
    <button v-if="items.length < total" type="button" class="quiet" :disabled="busy" @click="more">{{ $t('patients.more') }}</button>
  </template>
</template>
