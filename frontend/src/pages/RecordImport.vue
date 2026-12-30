<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api'
import { loadRegisters, type Register } from '../registers'
import { useAction } from '../useAction'

interface Report { register: string; added: number; merged: number; toCheck: number; existing: number; numbered: boolean; skipped: { row: number; code: string; reason: string }[]; ignored: string[] }

const { busy, error, run } = useAction()
const registers = ref<Register[]>([])
const register = ref('')
const file = ref<File | null>(null)
const report = ref<Report | null>(null)
const done = ref(false)
run(async () => { registers.value = (await loadRegisters()).registers })

const send = (confirmed: boolean) => run(async () => {
  const body = new FormData()
  body.append('file', file.value!, 'registre.xlsx')
  body.append('register', register.value)
  body.append('confirmed', String(confirmed))
  report.value = await api<Report>('POST', '/admin/records/import', body)
  done.value = confirmed
})
function reset() {
  file.value = null
  report.value = null
  done.value = false
  error.value = ''
}
function choose(e: Event) {
  const input = e.target as HTMLInputElement
  reset()
  file.value = input.files?.[0] ?? null
  if (file.value) send(false)
  input.value = ''
}
</script>

<template>
  <RouterLink to="/registres">← {{ $t('records.back') }}</RouterLink>
  <h1>{{ $t('records.importTitle') }}</h1>
  <div class="card">
    <p>{{ $t('records.importHelp') }}</p>
    <label>{{ $t('records.register') }}<select v-model="register" :disabled="busy" @change="reset"><option value="" disabled>{{ $t('records.pick') }}</option><option v-for="r in registers" :key="r.id" :value="r.id">{{ r.name }}</option></select></label>
    <label class="button quiet file" :class="{ off: busy || !register }">{{ $t('records.choose') }}<input type="file" accept=".xlsx" :disabled="busy || !register" @change="choose" /></label>
    <p v-if="file" class="muted">{{ file.name }}</p>
    <p v-if="busy" role="status">{{ $t('app.loading') }}</p>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
  </div>
  <div v-if="report" class="card">
    <h2>{{ report.register }}</h2>
    <p v-if="done" class="notice" role="status">{{ $t('records.imported', report.added) }}</p>
    <ul>
      <li v-if="!done">{{ $t('records.toAdd', report.added) }}</li>
      <li v-if="report.numbered">{{ $t('records.numbered') }}</li>
      <li v-if="report.merged">{{ $t('records.merged', { count: report.merged }) }}</li>
      <li v-if="report.toCheck">{{ $t('records.checkCount', { count: report.toCheck }) }}</li>
      <li v-if="report.existing">{{ $t('records.existing', { count: report.existing }) }}</li>
      <li v-if="report.skipped.length">{{ $t('records.skipped', { count: report.skipped.length }) }}</li>
      <li v-if="report.ignored.length">{{ $t('records.ignored', { list: report.ignored.join(', ') }) }}</li>
    </ul>
    <button v-if="!done && report.added" type="button" :disabled="busy" @click="send(true)">{{ $t('records.confirmImport', report.added) }}</button>
    <RouterLink v-if="done" to="/registres" class="button">{{ $t('records.see') }}</RouterLink>
    <details v-if="report.skipped.length">
      <summary>{{ $t('records.skippedList') }}</summary>
      <ul class="small"><li v-for="s in report.skipped" :key="s.row">{{ $t('records.skippedRow', { row: s.row, code: s.code || '—', reason: s.reason }) }}</li></ul>
    </details>
  </div>
</template>
