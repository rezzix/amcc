<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api, type Case, type CaseFile, type Field, type Form, type Priority } from '../api'
import CaseFields from '../CaseFields.vue'
import ConfirmButton from '../ConfirmButton.vue'
import { useAction } from '../useAction'

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { busy, error, run } = useAction()
const id = ref(route.params.id as string | undefined)
const form = ref<Form | null>(null)
const status = ref('DRAFT')
const files = ref<CaseFile[]>([])
const lastMessage = ref('')
const anonymous = ref(false)
const suspects = ref<string[]>([])
const uploading = ref(false)
const saved = ref(false)
const dirty = ref(false)
const step = ref<1 | 2 | 3>(1)
const openCard = ref(-1)
const data = reactive({
  code: '', priority: 'NORMAL' as Priority, ageYears: null as number | string | null, sex: null as string | null,
  question: '', clinical: {} as Record<string, string>,
})

const load = () => run(async () => {
  const [f, c] = await Promise.all([api<Form>('GET', '/form'), id.value ? api<Case>('GET', '/cases/' + id.value) : null])
  if (c && !['DRAFT', 'MORE_INFO'].includes(c.status)) { router.replace('/dossiers/' + c.id); return }
  data.code = f.code
  if (c) {
    const { code, priority, ageYears, sex, reason, question, clinical } = c
    Object.assign(data, { code, priority, ageYears, sex, question, clinical: { ...clinical } })
    // Cases started with the older form: their reason moves to the symptoms.
    if (reason) data.clinical.symptoms = [reason, clinical.symptoms].filter(Boolean).join('\n')
    status.value = c.status
    files.value = c.files
    lastMessage.value = c.messages.filter((m) => !m.mine).at(-1)?.body ?? ''
  }
  form.value = f
  watch(data, () => { dirty.value = true; saved.value = false }, { flush: 'sync' })
})
load()

async function go(to: 1 | 2 | 3, card = -1) {
  suspects.value = []
  saved.value = false
  openCard.value = card
  step.value = to
  await nextTick()
  scrollTo(0, 0)
}
/** Saves at each step, so a code already used is reported while its field is on screen. */
const next = () => run(async () => { await store(); await go(step.value === 1 ? 2 : 3) })
const filled = (fields: Field[]) => fields.filter((f) => data.clinical[f.key]).length

/** Goes to the screen, and the card, that holds the first suspected detail. */
function fix() {
  const found = (text?: string) => suspects.value.some((s) => text?.includes(s))
  const card = form.value!.sections.findIndex((s) => s.fields.some((f) => found(data.clinical[f.key])))
  if (card < 0 || found(data.question)) suspects.value = []
  else go(card === 0 ? 1 : 2, card)
}

async function store() {
  const body = { ...data, ageYears: data.ageYears === '' ? null : data.ageYears }
  dirty.value = false
  try {
    if (id.value) await api('PUT', '/cases/' + id.value, body)
    else {
      id.value = (await api<{ id: string }>('POST', '/cases', body)).id
      // Updates the address without reloading the page, so typing can continue.
      history.replaceState({ ...history.state, current: `/dossiers/${id.value}/modifier` }, '', `/dossiers/${id.value}/modifier`)
    }
  } catch (e) { dirty.value = true; throw e }
}
const save = async () => { saved.value = (await run(store)) && !dirty.value }

const submit = (confirmed: boolean) => run(async () => {
  suspects.value = []
  await store()
  const r = await api<{ suspects: string[] }>('POST', `/cases/${id.value}/submit?confirmed=${confirmed}`)
  if (r.suspects.length) suspects.value = r.suspects
  else await router.push('/dossiers/' + id.value)
})

/** Applies the photo's rotation before upload, because the server drops the metadata that holds it. */
async function upright(file: File): Promise<Blob> {
  if (file.type !== 'image/jpeg') return file
  const bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' })
  const scale = Math.min(1, 4000 / Math.max(bitmap.width, bitmap.height))
  const canvas = document.createElement('canvas')
  canvas.width = Math.round(bitmap.width * scale)
  canvas.height = Math.round(bitmap.height * scale)
  canvas.getContext('2d')!.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
  return new Promise((ok) => canvas.toBlob((b) => ok(b ?? file), 'image/jpeg', 0.92))
}

async function upload(e: Event) {
  const input = e.target as HTMLInputElement
  const chosen = [...(input.files ?? [])]
  uploading.value = true
  await run(async () => {
    if (!id.value) await store()
    try {
      for (const f of chosen) {
        const body = new FormData()
        body.append('file', await upright(f).catch(() => f), 'fichier') // the real name never leaves the device
        body.append('anonymous', 'true')
        await api('POST', `/cases/${id.value}/files`, body)
      }
    } finally {
      await refreshFiles()
    }
  })
  uploading.value = false
  input.value = ''
}
const refreshFiles = async () => { files.value = (await api<Case>('GET', '/cases/' + id.value)).files }
const removeFile = (f: CaseFile) => run(async () => { await api('DELETE', `/cases/${id.value}/files/${f.id}`); await refreshFiles() })
const removeCase = () => run(async () => {
  await api('DELETE', '/cases/' + id.value)
  dirty.value = false
  await router.push('/dossiers')
})

const warn = (e: BeforeUnloadEvent) => { if (dirty.value) e.preventDefault() }
onMounted(() => addEventListener('beforeunload', warn))
onBeforeUnmount(() => removeEventListener('beforeunload', warn))
onBeforeRouteLeave((to) => !dirty.value || to.path === '/connexion' || confirm(t('edit.leave')))
</script>

<template>
  <RouterLink to="/dossiers">← {{ $t('app.back') }}</RouterLink>
  <h1>{{ id ? $t('edit.editTitle', { code: data.code }) : $t('edit.newTitle') }}</h1>
  <p v-if="!form && !error" class="muted">{{ $t('app.loading') }}</p>
  <p v-if="!form && error" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <form v-if="form" class="stack" @submit.prevent="step < 3 ? next() : submit(false)">
    <p class="muted" role="status">{{ $t('edit.step', { n: step }) }}</p>
    <div v-if="step === 1" class="notice urgent"><strong>{{ $t('edit.emergency') }}</strong><br />{{ form.responseTime }}</div>
    <div v-if="step !== 2 && status === 'DRAFT' && form.full" class="notice urgent">{{ form.full }}</div>
    <div v-if="status === 'MORE_INFO'" class="notice">{{ $t('edit.infoRequested') }}<blockquote v-if="lastMessage">{{ lastMessage }}</blockquote></div>

    <section v-if="step === 1" class="card">
      <h2>{{ $t('edit.basics') }}</h2>
      <div class="grid">
        <label>{{ $t('edit.code') }}
          <input :value="data.code" class="code-input" maxlength="4" minlength="4" pattern="[A-Z]{4}" autocomplete="off" required aria-describedby="code-help"
            @input="data.code = ($event.target as HTMLInputElement).value = ($event.target as HTMLInputElement).value.toUpperCase().replace(/[^A-Z]/g, '')" />
        </label>
        <label>{{ $t('edit.age') }}<input v-model.number="data.ageYears" type="number" min="0" max="120" step="1" inputmode="numeric" required /></label>
        <label>{{ $t('edit.sex') }}
          <select v-model="data.sex" required><option v-for="s in ['F', 'M', 'N']" :key="s" :value="s">{{ $t('sex.' + s) }}</option></select>
        </label>
        <label>{{ $t('edit.priority') }}
          <select v-model="data.priority"><option v-for="p in ['LOW', 'NORMAL', 'HIGH']" :key="p" :value="p">{{ $t('priority.' + p) }}</option></select>
        </label>
      </div>
      <p id="code-help" class="muted">{{ $t('edit.codeHelp') }}</p>
      <p class="muted">{{ $t('edit.anonymity') }}</p>
      <CaseFields :fields="form.sections[0].fields" :clinical="data.clinical" />
    </section>

    <template v-if="step === 2">
    <div><h2>{{ $t('edit.restTitle') }}</h2><p class="muted">{{ $t('edit.restHelp') }}</p></div>
    <template v-for="(s, i) in form.sections" :key="s.title">
      <details v-if="i > 0" class="card" :open="i === openCard">
        <summary><h2>{{ s.title }}</h2> <small v-if="filled(s.fields)" class="muted">{{ $t('edit.filled', { n: filled(s.fields) }) }}</small></summary>
        <CaseFields :fields="s.fields" :clinical="data.clinical" />
      </details>
    </template>
    <details class="card">
      <summary><h2>{{ $t('edit.files') }}</h2> <small v-if="files.length" class="muted">{{ files.length }}</small></summary>
      <p class="muted">{{ $t('edit.filesHelp') }}</p>
      <ul v-if="files.length" class="files">
        <li v-for="(f, i) in files" :key="f.id">
          <a :href="`/api/cases/${id}/files/${f.id}`" target="_blank" rel="noopener">
            <img v-if="f.contentType.startsWith('image/')" :src="`/api/cases/${id}/files/${f.id}`" :alt="$t('view.image', { n: i + 1 })" />
            <span v-else class="pdf">{{ $t('view.document', { n: i + 1 }) }}</span>
          </a>
          <button type="button" class="link" :disabled="busy" @click="removeFile(f)">{{ $t('edit.remove') }}</button>
        </li>
      </ul>
      <label class="check"><input v-model="anonymous" type="checkbox" />{{ $t('edit.filesConfirm') }}</label>
      <label class="button quiet file" :class="{ off: !anonymous || busy }">
        {{ $t(uploading ? 'edit.uploading' : 'edit.addFile') }}
        <input type="file" multiple accept="image/jpeg,image/png,application/pdf" :disabled="!anonymous || busy" @change="upload" />
      </label>
    </details>
    </template>

    <section v-if="step === 3" class="card">
      <h2>{{ $t('edit.askTitle') }}</h2>
      <p>{{ $t('edit.askHelp') }}</p>
      <label>{{ $t('edit.question') }}<textarea v-model="data.question" rows="5" maxlength="4000" required /></label>
      <p class="muted">{{ $t('edit.anonymity') }}</p>
    </section>

    <div v-if="suspects.length" class="alert" role="alert">
      <strong>{{ $t('edit.suspectsTitle') }}</strong>
      <ul><li v-for="s in suspects" :key="s">{{ s }}</li></ul>
      <p>{{ $t('edit.suspectsHelp') }}</p>
      <div class="row">
        <button type="button" @click="fix">{{ $t('edit.fix') }}</button>
        <button type="button" class="quiet" :disabled="busy" @click="submit(true)">{{ $t('edit.sendAnyway') }}</button>
      </div>
    </div>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <div v-if="!suspects.length" class="row actions">
      <button :disabled="busy">{{ $t(step < 3 ? 'edit.next' : 'edit.submit') }}</button>
      <button v-if="step > 1" type="button" class="quiet" :disabled="busy" @click="go(step === 3 ? 2 : 1)">{{ $t('edit.previous') }}</button>
      <button type="button" class="quiet" :disabled="busy" @click="save">{{ $t('edit.save') }}</button>
      <span v-if="saved" class="muted" role="status">✓ {{ $t('edit.saved') }}</span>
      <ConfirmButton v-if="id && status === 'DRAFT'" :label="$t('edit.delete')" :confirm="$t('edit.confirmDelete')" :disabled="busy" @confirmed="removeCase" />
    </div>
  </form>
</template>
