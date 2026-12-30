<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import ConfirmButton from '../ConfirmButton.vue'
import { useAction } from '../useAction'

interface Field { key: string; label: string; diseases: string[] }
interface Register { disease: string; prefix: string; next: number }
interface Patient { id: string; code: string; disease: string; sex: 'F' | 'M' | null; birthYear: number | null; data: Record<string, string>; toCheck: boolean; importNote: string; notes: { id: string; day: string; body: string }[] }

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { busy, error, run } = useAction()
const isNew = route.path === '/patients/nouveau'
const url = '/admin/patients' + (isNew ? '' : '/' + route.params.id)
const registers = ref<Register[]>([])
const register = ref<Register | null>(null)
const sections = ref<{ title: string; fields: Field[] }[]>([])
const p = ref<Patient | null>(null)
const editing = ref(isNew)
const dirty = ref(false)
const form = reactive({ code: '', sex: null as string | null, birthYear: null as number | string | null, data: {} as Record<string, string>, toCheck: false })
const local = new Date()
const today = `${local.getFullYear()}-${String(local.getMonth() + 1).padStart(2, '0')}-${String(local.getDate()).padStart(2, '0')}`
const day = ref(today)
const note = ref('')

const refresh = async () => { p.value = await api<Patient>('GET', url) }
const load = () => run(async () => {
  if (!sections.value.length) ({ registers: registers.value, sections: sections.value } = await api<{ registers: Register[]; sections: { title: string; fields: Field[] }[] }>('GET', '/admin/patients/form'))
  if (!isNew) await refresh()
})
load()
watch(form, () => { dirty.value = true }, { flush: 'sync' })

const disease = computed(() => (isNew ? register.value?.disease : p.value?.disease) ?? '')
/** The fields of the register, and any other one that already holds a value. */
const shown = computed(() => sections.value.map((s) => ({ title: s.title, fields: s.fields.filter((f) => f.diseases.includes(disease.value) || p.value?.data[f.key]) })).filter((s) => s.fields.length))

function choose(r: Register) {
  const before = dirty.value
  register.value = r
  form.code = r.prefix + r.next
  dirty.value = before
}

function edit() {
  const { code, sex, birthYear, data, toCheck } = p.value!
  Object.assign(form, { code, sex, birthYear, data: { ...data }, toCheck })
  dirty.value = false
  editing.value = true
}
/** Text typed before switching to a register without that field is left out. */
const visible = () => Object.fromEntries(shown.value.flatMap((s) => s.fields).map((f) => [f.key, form.data[f.key]]).filter(([, v]) => v))
const body = () => ({ ...form, data: visible(), birthYear: form.birthYear === '' ? null : form.birthYear })
const save = () => run(async () => {
  if (isNew) {
    const { id } = await api<{ id: string }>('POST', url, body())
    dirty.value = false
    await router.replace('/patients/' + id)
  } else {
    await api('PUT', url, body())
    dirty.value = false
    editing.value = false
    await refresh()
  }
})
const checked = () => run(async () => {
  const { code, sex, birthYear, data } = p.value!
  await api('PUT', url, { code, sex, birthYear, data, toCheck: false })
  await refresh()
})
const cancel = () => { if (isNew) router.push('/patients'); else { editing.value = false; dirty.value = false } }
const addNote = () => run(async () => { await api('POST', url + '/notes', { day: day.value, body: note.value }); note.value = ''; day.value = today; await refresh() })
const removeNote = (id: string) => run(async () => { await api('DELETE', `${url}/notes/${id}`); await refresh() })
const remove = () => run(async () => { await api('DELETE', url); await router.push('/patients') })
const showDay = (d: string) => d.split('-').reverse().join('/')

const unsaved = () => (editing.value && dirty.value) || !!note.value.trim()
const warn = (e: BeforeUnloadEvent) => { if (unsaved()) e.preventDefault() }
onMounted(() => addEventListener('beforeunload', warn))
onBeforeUnmount(() => removeEventListener('beforeunload', warn))
onBeforeRouteLeave((to) => !unsaved() || to.path === '/connexion' || confirm(t('edit.leave')))
</script>

<template>
  <RouterLink to="/patients">← {{ $t('patients.back') }}</RouterLink>
  <p v-if="!p && !isNew && !error" class="muted">{{ $t('app.loading') }}</p>
  <h1 v-if="isNew">{{ $t('patients.new') }}</h1>
  <div v-if="p" class="bar">
    <h1><span class="code">{{ p.code }}</span> {{ [p.sex && $t('sex.' + p.sex), p.birthYear && $t('list.years', { n: new Date().getFullYear() - p.birthYear })].filter(Boolean).join(', ') }}</h1>
    <span class="badge">{{ $t('disease.' + p.disease) }}</span>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button v-if="!p && !isNew" class="link" @click="load">{{ $t('app.retry') }}</button></p>

  <form v-if="editing && sections.length" class="stack" @submit.prevent="save">
    <section v-if="isNew" class="card">
      <h2 id="register">{{ $t('patients.chooseRegister') }}</h2>
      <div class="chips" role="group" aria-labelledby="register">
        <button v-for="r in registers" :key="r.disease" type="button" class="chip" :aria-pressed="register?.disease === r.disease" @click="choose(r)">{{ $t('disease.' + r.disease) }}</button>
      </div>
    </section>
    <template v-if="!isNew || register">
    <section class="card">
      <h2>{{ $t('patients.identity') }}</h2>
      <div class="grid">
        <label v-if="isNew">{{ $t('patients.code') }}<input v-model.trim="form.code" :pattern="register!.prefix + '[1-9][0-9]{0,4}(bis)?'" :title="$t('patients.codeFormat', { prefix: register!.prefix })" maxlength="10" autocapitalize="none" autocomplete="off" required aria-describedby="pcode" /></label>
        <label>{{ $t('edit.sex') }}<select v-model="form.sex"><option :value="null">{{ $t('sex.N') }}</option><option value="F">{{ $t('sex.F') }}</option><option value="M">{{ $t('sex.M') }}</option></select></label>
        <label>{{ $t('patients.birthYear') }}<input v-model.number="form.birthYear" type="number" min="1900" :max="new Date().getFullYear()" step="1" inputmode="numeric" /></label>
      </div>
      <p v-if="isNew" id="pcode" class="muted">{{ $t('patients.codeHelp') }}</p>
      <label v-if="!isNew" class="check"><input v-model="form.toCheck" type="checkbox" />{{ $t('patients.toCheck') }}</label>
    </section>
    <section v-for="s in shown" :key="s.title" class="card">
      <h2>{{ s.title }}</h2>
      <label v-for="f in s.fields" :key="f.key">{{ f.label }}<textarea v-model="form.data[f.key]" class="line" rows="1" maxlength="5000" /></label>
    </section>
    </template>
    <div class="row actions">
      <button v-if="!isNew || register" :disabled="busy">{{ $t('edit.save') }}</button>
      <button type="button" class="quiet" :disabled="busy" @click="cancel">{{ $t('app.cancel') }}</button>
    </div>
  </form>

  <div v-else-if="p" class="columns">
    <div class="stack">
      <section v-if="p.importNote" class="card">
        <div class="bar"><h2>{{ $t('patients.importNote') }}</h2><span v-if="p.toCheck" class="badge MORE_INFO">{{ $t('patients.toCheck') }}</span></div>
        <p class="pre">{{ p.importNote }}</p>
        <button v-if="p.toCheck" type="button" class="quiet" :disabled="busy" @click="checked">{{ $t('patients.markChecked') }}</button>
      </section>
      <section v-for="s in shown.filter((x) => x.fields.some((f) => p!.data[f.key]))" :key="s.title" class="card">
        <h2>{{ s.title }}</h2>
        <dl><template v-for="f in s.fields.filter((x) => p!.data[x.key])" :key="f.key"><dt>{{ f.label }}</dt><dd class="pre">{{ p.data[f.key] }}</dd></template></dl>
      </section>
      <div class="row">
        <button type="button" @click="edit">{{ $t('patients.edit') }}</button>
        <ConfirmButton :label="$t('patients.delete')" :confirm="$t('view.confirmDelete')" :disabled="busy" @confirmed="remove" />
      </div>
    </div>
    <section class="card">
      <h2>{{ $t('patients.notes') }}</h2>
      <form @submit.prevent="addNote">
        <label>{{ $t('patients.day') }}<input v-model="day" type="date" required /></label>
        <label>{{ $t('patients.note') }}<textarea v-model="note" rows="3" maxlength="10000" required /></label>
        <button class="quiet" :disabled="busy || !note.trim()">{{ $t('patients.addNote') }}</button>
      </form>
      <p v-if="!p.notes.length" class="muted">{{ $t('patients.noNotes') }}</p>
      <div v-for="n in p.notes" :key="n.id" class="message">
        <small class="muted">{{ showDay(n.day) }}</small>
        <p class="pre">{{ n.body }}</p>
        <ConfirmButton :label="$t('edit.remove')" :confirm="$t('edit.confirmDelete')" :disabled="busy" @confirmed="removeNote(n.id)" />
      </div>
    </section>
  </div>
</template>
