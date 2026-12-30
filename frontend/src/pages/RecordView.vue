<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import ConfirmButton from '../ConfirmButton.vue'
import { choices, loadRegisters, sections, type Register } from '../registers'
import { useAction } from '../useAction'

interface Case {
  id: string; code: string; registerId: string; patientId: string; patientNumber: number; sex: 'F' | 'M' | null; birthYear: number | null; data: Record<string, string>
  toCheck: boolean; importNote: string; notes: { id: string; day: string; body: string }[]; others: { id: string; code: string; register: string }[]
}

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { busy, error, run } = useAction()
const isNew = route.path === '/registres/nouveau'
/** Adding a case to the patient of this existing one. */
const withId = isNew ? (route.query.avec as string | undefined) : undefined
const url = '/admin/records' + (isNew ? '' : '/' + route.params.id)
const registers = ref<Register[]>([])
const register = ref<Register | null>(null)
const p = ref<Case | null>(null)
const known = ref<Case | null>(null)
const editing = ref(isNew)
const dirty = ref(false)
const form = reactive({ code: '', sex: null as string | null, birthYear: null as number | string | null, data: {} as Record<string, string>, toCheck: false })
const local = new Date()
const today = `${local.getFullYear()}-${String(local.getMonth() + 1).padStart(2, '0')}-${String(local.getDate()).padStart(2, '0')}`
const day = ref(today)
const note = ref('')
const linkCode = ref('')

const refresh = async () => {
  p.value = await api<Case>('GET', url)
  register.value = registers.value.find((r) => r.id === p.value!.registerId) ?? null
}
const load = () => run(async () => {
  registers.value = (await loadRegisters()).registers
  if (!isNew) return refresh()
  if (withId) known.value = await api<Case>('GET', '/admin/records/' + withId)
  const asked = available.value.find((r) => r.id === route.query.registre)
  if (asked) choose(asked)
})
watch(form, () => { dirty.value = true }, { flush: 'sync' })

/** A patient has at most one case per register. */
const available = computed(() => {
  const k = known.value
  return k ? registers.value.filter((r) => r.id !== k.registerId && !k.others.some((o) => o.register === r.name)) : registers.value
})
const groups = computed(() => sections(register.value?.fields ?? []))

function choose(r: Register) {
  const before = dirty.value
  register.value = r
  form.code = r.prefix + r.next
  dirty.value = before
}
load()

function edit() {
  const { code, sex, birthYear, data, toCheck } = p.value!
  Object.assign(form, { code, sex, birthYear, data: { ...data }, toCheck })
  dirty.value = false
  editing.value = true
}
/** Only the fields of the register: text typed before choosing another register is left out. */
const visible = (data: Record<string, string>) => Object.fromEntries(register.value!.fields.map((f) => [f.id, data[f.id]]).filter(([, v]) => v))
const save = () => run(async () => {
  const birthYear = form.birthYear === '' ? null : form.birthYear
  const body = { sex: form.sex, birthYear, data: visible(form.data), toCheck: form.toCheck }
  if (isNew) {
    const { id } = await api<{ id: string }>('POST', url, { ...body, registerId: register.value!.id, code: form.code, patientId: known.value?.patientId ?? null })
    dirty.value = false
    await router.replace('/registres/' + id)
  } else {
    await api('PUT', url, body)
    dirty.value = false
    editing.value = false
    await refresh()
  }
})
const checked = () => run(async () => {
  const { sex, birthYear, data } = p.value!
  await api('PUT', url, { sex, birthYear, data: visible(data), toCheck: false })
  await refresh()
})
const link = (code: string | null) => run(async () => { await api('POST', url + '/patient', { code }); linkCode.value = ''; await refresh() })
const cancel = () => { if (isNew) router.push(withId ? '/registres/' + withId : '/registres'); else { editing.value = false; dirty.value = false } }
const addNote = () => run(async () => { await api('POST', url + '/notes', { day: day.value, body: note.value }); note.value = ''; day.value = today; await refresh() })
const removeNote = (id: string) => run(async () => { await api('DELETE', `${url}/notes/${id}`); await refresh() })
const remove = () => run(async () => { await api('DELETE', url); await router.push('/registres') })
const showDay = (d: string) => d.split('-').reverse().join('/')

const unsaved = () => (editing.value && dirty.value) || !!note.value.trim()
const warn = (e: BeforeUnloadEvent) => { if (unsaved()) e.preventDefault() }
onMounted(() => addEventListener('beforeunload', warn))
onBeforeUnmount(() => removeEventListener('beforeunload', warn))
onBeforeRouteLeave((to) => !unsaved() || to.path === '/connexion' || confirm(t('edit.leave')))
</script>

<template>
  <RouterLink to="/registres">← {{ $t('records.back') }}</RouterLink>
  <p v-if="!registers.length && !error" class="muted">{{ $t('app.loading') }}</p>
  <h1 v-if="isNew">{{ $t('records.new') }}</h1>
  <div v-if="p" class="bar">
    <h1><span class="code">{{ p.code }}</span> {{ [p.sex && $t('sex.' + p.sex), p.birthYear && $t('list.years', { n: new Date().getFullYear() - p.birthYear })].filter(Boolean).join(', ') }}</h1>
    <span class="badge">{{ register?.name }}</span>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button v-if="!registers.length || (!isNew && !p)" class="link" @click="load">{{ $t('app.retry') }}</button></p>

  <form v-if="editing && registers.length" class="stack" @submit.prevent="save">
    <section v-if="isNew" class="card">
      <h2 id="register">{{ $t('records.chooseRegister') }}</h2>
      <div class="chips" role="group" aria-labelledby="register">
        <button v-for="r in available" :key="r.id" type="button" class="chip" :aria-pressed="register?.id === r.id" @click="choose(r)">{{ r.name }}</button>
      </div>
    </section>
    <template v-if="register">
      <section class="card">
        <h2>{{ $t('records.patient') }}</h2>
        <p v-if="known">{{ $t('records.samePatient', { n: known.patientNumber, codes: [known.code, ...known.others.map((o) => o.code)].join(', ') }) }}</p>
        <div class="grid">
          <label v-if="isNew">{{ $t('records.code') }}<input v-model.trim="form.code" :pattern="register.prefix + '[1-9][0-9]{0,4}(bis)?'" :title="$t('records.codeFormat', { prefix: register.prefix })" maxlength="12" autocapitalize="none" autocomplete="off" required aria-describedby="pcode" /></label>
          <template v-if="!known">
            <label>{{ $t('edit.sex') }}<select v-model="form.sex"><option :value="null">{{ $t('sex.N') }}</option><option value="F">{{ $t('sex.F') }}</option><option value="M">{{ $t('sex.M') }}</option></select></label>
            <label>{{ $t('records.birthYear') }}<input v-model.number="form.birthYear" type="number" min="1900" :max="new Date().getFullYear()" step="1" inputmode="numeric" /></label>
          </template>
        </div>
        <p v-if="isNew" id="pcode" class="muted">{{ $t('records.codeHelp') }}</p>
        <p v-if="isNew && !known" class="muted">{{ $t('records.alreadyKnown') }}</p>
        <label v-if="!isNew" class="check"><input v-model="form.toCheck" type="checkbox" />{{ $t('records.toCheck') }}</label>
      </section>
      <section v-for="s in groups" :key="s.title" class="card">
        <h2>{{ s.title }}</h2>
        <label v-for="f in s.fields" :key="f.id">{{ f.label }}
          <template v-if="f.choices && !form.data[f.id]?.includes('\n')">
            <input v-model="form.data[f.id]" :list="'l-' + f.id" maxlength="5000" autocomplete="off" />
            <datalist :id="'l-' + f.id"><option v-for="c in choices(f)" :key="c" :value="c" /></datalist>
          </template>
          <textarea v-else v-model="form.data[f.id]" class="line" rows="1" maxlength="5000" />
        </label>
      </section>
    </template>
    <div class="row actions">
      <button v-if="register" :disabled="busy">{{ $t('edit.save') }}</button>
      <button type="button" class="quiet" :disabled="busy" @click="cancel">{{ $t('app.cancel') }}</button>
    </div>
  </form>

  <div v-else-if="p" class="columns">
    <div class="stack">
      <section v-if="p.importNote || p.toCheck" class="card">
        <div class="bar"><h2>{{ $t('records.importNote') }}</h2><span v-if="p.toCheck" class="badge MORE_INFO">{{ $t('records.toCheck') }}</span></div>
        <p v-if="p.importNote" class="pre">{{ p.importNote }}</p>
        <button v-if="p.toCheck" type="button" class="quiet" :disabled="busy" @click="checked">{{ $t('records.markChecked') }}</button>
      </section>
      <section v-for="s in groups.filter((x) => x.fields.some((f) => p!.data[f.id]))" :key="s.title" class="card">
        <h2>{{ s.title }}</h2>
        <dl><template v-for="f in s.fields.filter((x) => p!.data[x.id])" :key="f.id"><dt>{{ f.label }}</dt><dd class="pre">{{ p.data[f.id] }}</dd></template></dl>
      </section>
      <div class="row">
        <button type="button" @click="edit">{{ $t('records.edit') }}</button>
        <ConfirmButton :label="$t('records.delete')" :confirm="$t('view.confirmDelete')" :disabled="busy" @confirmed="remove" />
      </div>
    </div>
    <div class="stack">
      <section class="card">
        <h2>{{ $t('records.patientCode', { n: p.patientNumber }) }}</h2>
        <p v-if="!p.others.length" class="muted">{{ $t('records.onlyCase') }}</p>
        <ul v-else class="list">
          <li v-for="o in p.others" :key="o.id"><RouterLink :to="'/registres/' + o.id"><span class="code">{{ o.code }}</span> {{ o.register }}</RouterLink></li>
        </ul>
        <RouterLink :to="{ path: '/registres/nouveau', query: { avec: p.id } }" class="button quiet file">{{ $t('records.addCase') }}</RouterLink>
        <details>
          <summary>{{ $t('records.linkTitle') }}</summary>
          <form @submit.prevent="link(linkCode)">
            <p class="muted">{{ $t('records.linkHelp') }}</p>
            <label>{{ $t('records.linkCode') }}<input v-model.trim="linkCode" maxlength="12" autocapitalize="none" autocomplete="off" required /></label>
            <button class="quiet" :disabled="busy || !linkCode">{{ $t('records.link') }}</button>
          </form>
        </details>
        <ConfirmButton v-if="p.others.length" :label="$t('records.unlink')" :confirm="$t('records.confirmUnlink')" :disabled="busy" @confirmed="link(null)" />
      </section>
      <section class="card">
        <h2>{{ $t('records.notes') }}</h2>
        <form @submit.prevent="addNote">
          <label>{{ $t('records.day') }}<input v-model="day" type="date" required /></label>
          <label>{{ $t('records.note') }}<textarea v-model="note" rows="3" maxlength="10000" required /></label>
          <button class="quiet" :disabled="busy || !note.trim()">{{ $t('records.addNote') }}</button>
        </form>
        <p v-if="!p.notes.length" class="muted">{{ $t('records.noNotes') }}</p>
        <div v-for="n in p.notes" :key="n.id" class="message">
          <small class="muted">{{ showDay(n.day) }}</small>
          <p class="pre">{{ n.body }}</p>
          <ConfirmButton :label="$t('edit.remove')" :confirm="$t('edit.confirmDelete')" :disabled="busy" @confirmed="removeNote(n.id)" />
        </div>
      </section>
    </div>
  </div>
</template>
