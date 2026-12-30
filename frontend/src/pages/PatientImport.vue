<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api'
import { useAction } from '../useAction'

interface Report { disease: string; added: number; merged: number; toCheck: number; existing: number; skipped: { row: number; code: string; reason: string }[] }

const { busy, error, run } = useAction()
const file = ref<File | null>(null)
const report = ref<Report | null>(null)
const done = ref(false)

const send = (confirmed: boolean) => run(async () => {
  const body = new FormData()
  body.append('file', file.value!, 'registre.xlsx')
  body.append('confirmed', String(confirmed))
  report.value = await api<Report>('POST', '/admin/patients/import', body)
  done.value = confirmed
})
function choose(e: Event) {
  const input = e.target as HTMLInputElement
  file.value = input.files?.[0] ?? null
  report.value = null
  done.value = false
  if (file.value) send(false)
  input.value = ''
}
</script>

<template>
  <RouterLink to="/patients">← {{ $t('patients.back') }}</RouterLink>
  <h1>{{ $t('patients.importTitle') }}</h1>
  <div class="card">
    <p>{{ $t('patients.importHelp') }}</p>
    <label class="button quiet file" :class="{ off: busy }">{{ $t('patients.choose') }}<input type="file" accept=".xlsx" :disabled="busy" @change="choose" /></label>
    <p v-if="file" class="muted">{{ file.name }}</p>
    <p v-if="busy" role="status">{{ $t('app.loading') }}</p>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
  </div>
  <div v-if="report" class="card">
    <h2>{{ $t('disease.' + report.disease) }}</h2>
    <p v-if="done" class="notice" role="status">{{ $t('patients.imported', report.added) }}</p>
    <ul>
      <li v-if="!done">{{ $t('patients.toAdd', report.added) }}</li>
      <li v-if="report.merged">{{ $t('patients.merged', report.merged) }}</li>
      <li v-if="report.toCheck">{{ $t('patients.checkCount', report.toCheck) }}</li>
      <li v-if="report.existing">{{ $t('patients.existing', report.existing) }}</li>
      <li v-if="report.skipped.length">{{ $t('patients.skipped', report.skipped.length) }}</li>
    </ul>
    <button v-if="!done && report.added" type="button" :disabled="busy" @click="send(true)">{{ $t('patients.confirmImport', report.added) }}</button>
    <RouterLink v-if="done" to="/patients" class="button">{{ $t('patients.see') }}</RouterLink>
    <details v-if="report.skipped.length">
      <summary>{{ $t('patients.skippedList') }}</summary>
      <ul class="small"><li v-for="s in report.skipped" :key="s.row">{{ $t('patients.skippedRow', { row: s.row, code: s.code || '—', reason: s.reason }) }}</li></ul>
    </details>
  </div>
</template>
