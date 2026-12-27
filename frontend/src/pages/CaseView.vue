<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, session, type Ai, type Case, type Form } from '../api'
import ConfirmButton from '../ConfirmButton.vue'
import RichText from '../RichText.vue'
import { formatDate, useAction } from '../useAction'

const admin = session.user?.role === 'ADMIN'
const route = useRoute()
const router = useRouter()
const url = '/cases/' + route.params.id
const { busy, error, run } = useAction()
const c = ref<Case | null>(null)
const form = ref<Form | null>(null)
const message = ref('')
const question = ref('')
const asking = ref(false)
const answer = ref('')
const note = ref('')
let timer = 0
let alive = true

async function refresh() {
  c.value = await api<Case>('GET', url)
  poll()
}
const load = () => run(async () => {
  if (!form.value) form.value = await api<Form>('GET', '/form')
  await refresh()
  answer.value = c.value!.answerDraft ?? c.value!.answer ?? ''
})
load()

function poll() {
  clearTimeout(timer)
  if (!alive || !admin || c.value?.ai?.status !== 'PENDING') return
  timer = window.setTimeout(async () => {
    try { c.value!.ai = await api<Ai>('GET', `/admin${url}/ai`) } catch { /* next attempt will tell */ }
    poll()
  }, 4000)
}
onBeforeUnmount(() => { alive = false; clearTimeout(timer) })

const act = (path: string) => run(async () => { await api('POST', path); await refresh() })
const send = () => run(async () => { await api('POST', url + '/messages', { text: message.value }); message.value = ''; await refresh() })
const ask = () => run(async () => {
  await api('POST', `/admin${url}/request-info`, { text: question.value })
  question.value = ''
  asking.value = false
  await refresh()
})
async function saveAnswer(publish: boolean) {
  note.value = ''
  const ok = await run(async () => { await api('PUT', `/admin${url}/answer`, { text: answer.value, publish }); await refresh() })
  if (ok) note.value = publish ? 'answer.published' : 'edit.saved'
}
const remove = () => run(async () => { await api('DELETE', url); await router.push('/dossiers') })

const sections = computed(() => form.value?.sections.map((s) => ({
  title: s.title,
  filled: s.fields.filter((f) => c.value?.clinical[f.key]),
  missing: s.fields.filter((f) => !c.value?.clinical[f.key]).map((f) => f.label).join(', '),
})) ?? [])
</script>

<template>
  <RouterLink to="/dossiers">← {{ $t('app.back') }}</RouterLink>
  <p v-if="!c && !error" class="muted">{{ $t('app.loading') }}</p>
  <p v-if="error" class="alert" role="alert">{{ error }} <button v-if="!c" class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <template v-if="c">
    <div class="bar">
      <h1><span class="code">{{ c.code }}</span> {{ $t('list.years', { n: c.ageYears }) }}, {{ $t('sex.' + c.sex) }}</h1>
      <span class="badges">
        <span v-if="c.priority !== 'NORMAL'" class="badge" :class="{ high: c.priority === 'HIGH' }">{{ $t('priority.' + c.priority) }}</span>
        <span class="badge" :class="c.status">{{ $t('status.' + c.status) }}</span>
      </span>
    </div>
    <p class="muted">
      <template v-if="admin">{{ $t('view.from', { name: c.ownerName }) }} · </template>
      <template v-if="c.submittedAt">{{ $t('view.submittedAt', { date: formatDate(c.submittedAt) }) }}</template>
    </p>

    <div :class="admin ? 'columns' : 'stack'">
      <div class="stack">
        <section v-if="!admin && c.answer" class="card answer">
          <h2>{{ $t('view.answer') }}</h2>
          <p class="pre">{{ c.answer }}</p>
          <p class="muted">{{ formatDate(c.answeredAt!) }} · {{ $t('view.answerNote') }}</p>
        </section>
        <p v-if="!admin && c.status === 'SUBMITTED'" class="notice">{{ $t('view.waiting') }} {{ form?.responseTime }}</p>
        <RouterLink v-if="!admin && c.status === 'MORE_INFO'" :to="`/dossiers/${c.id}/modifier`" class="button">{{ $t('view.complete') }}</RouterLink>

        <section class="card">
          <template v-if="c.reason"><h2>{{ $t('view.reason') }}</h2><p class="pre">{{ c.reason }}</p></template>
          <h2>{{ $t(admin ? 'view.question' : 'view.yourQuestion') }}</h2><p class="pre">{{ c.question }}</p>
        </section>
        <section v-for="s in sections" :key="s.title" class="card">
          <h2>{{ s.title }}</h2>
          <dl v-if="s.filled.length">
            <template v-for="f in s.filled" :key="f.key">
              <dt>{{ f.label }}</dt>
              <dd class="pre" :class="{ flags: f.key === 'redFlags' }">{{ c.clinical[f.key] }}</dd>
            </template>
          </dl>
          <p v-if="s.missing" class="muted small">{{ $t('view.empty', { fields: s.missing }) }}</p>
        </section>
        <section v-if="c.files.length" class="card">
          <h2>{{ $t('view.files') }}</h2>
          <ul class="files">
            <li v-for="(f, i) in c.files" :key="f.id">
              <a :href="`/api${url}/files/${f.id}`" target="_blank" rel="noopener">
                <img v-if="f.contentType.startsWith('image/')" :src="`/api${url}/files/${f.id}`" :alt="$t('view.image', { n: i + 1 })" />
                <span v-else class="pdf">{{ $t('view.document', { n: i + 1 }) }}</span>
              </a>
            </li>
          </ul>
        </section>
      </div>

      <div class="stack">
        <section v-if="admin" class="card ai">
          <div class="bar"><h2>{{ $t('ai.title') }}</h2><span class="badge">{{ $t('ai.private') }}</span></div>
          <p v-if="!c.ai">{{ $t('ai.none') }}</p>
          <p v-else-if="c.ai.status === 'PENDING'" role="status">{{ $t('ai.pending') }}</p>
          <p v-else-if="c.ai.status === 'FAILED'">{{ $t('ai.failed') }}</p>
          <template v-else>
            <p class="notice urgent small">{{ $t('ai.warning') }}</p>
            <RichText :text="c.ai.content ?? ''" />
            <p class="muted small">{{ $t('ai.model', { model: c.ai.model }) }}</p>
          </template>
          <button v-if="c.ai?.status !== 'PENDING'" type="button" class="quiet" :disabled="busy" @click="act(`/admin${url}/ai`)">{{ $t('ai.rerun') }}</button>
        </section>

        <section v-if="admin && c.status !== 'CLOSED'" class="card answer">
          <h2>{{ $t('answer.title') }}</h2>
          <textarea v-model="answer" rows="10" maxlength="20000" :placeholder="$t('answer.placeholder')" :aria-label="$t('answer.title')" @input="note = ''" />
          <div class="row">
            <button type="button" :disabled="busy || !answer.trim()" @click="saveAnswer(true)">{{ $t(c.answer ? 'answer.update' : 'answer.publish') }}</button>
            <button type="button" class="quiet" :disabled="busy" @click="saveAnswer(false)">{{ $t('answer.saveDraft') }}</button>
            <button v-if="c.status !== 'MORE_INFO' && !asking" type="button" class="quiet" @click="asking = true">{{ $t('answer.ask') }}</button>
            <span v-if="note" class="muted" role="status">✓ {{ $t(note) }}</span>
          </div>
          <form v-if="asking" @submit.prevent="ask">
            <label>{{ $t('answer.ask') }}<textarea v-model="question" rows="3" maxlength="5000" required :placeholder="$t('answer.askPlaceholder')" /></label>
            <div class="row">
              <button :disabled="busy">{{ $t('answer.askSend') }}</button>
              <button type="button" class="quiet" @click="asking = false">{{ $t('app.cancel') }}</button>
            </div>
          </form>
        </section>
        <section v-if="admin && c.status === 'CLOSED' && c.answer" class="card answer"><h2>{{ $t('answer.title') }}</h2><p class="pre">{{ c.answer }}</p></section>

        <section class="card">
          <h2>{{ $t('view.messages') }}</h2>
          <p v-if="!c.messages.length" class="muted">{{ $t('view.noMessages') }}</p>
          <div v-for="m in c.messages" :key="m.id" class="message" :class="{ mine: m.mine }">
            <small class="muted">{{ m.mine ? $t('view.you') : m.author }} · {{ formatDate(m.createdAt) }}</small>
            <p class="pre">{{ m.body }}</p>
          </div>
          <form v-if="c.status !== 'CLOSED'" @submit.prevent="send">
            <label>{{ $t('view.message') }}<textarea v-model="message" rows="2" maxlength="5000" required /></label>
            <button class="quiet" :disabled="busy || !message.trim()">{{ $t('view.send') }}</button>
          </form>
        </section>

        <div class="row">
          <button v-if="c.status === 'ANSWERED'" type="button" class="quiet" :disabled="busy" @click="act(url + '/close')">{{ $t('view.close') }}</button>
          <button v-if="c.status === 'CLOSED'" type="button" class="quiet" :disabled="busy" @click="act(url + '/reopen')">{{ $t('view.reopen') }}</button>
          <ConfirmButton v-if="admin" :label="$t('view.delete')" :confirm="$t('view.confirmDelete')" :disabled="busy" @confirmed="remove" />
        </div>
      </div>
    </div>
  </template>
</template>
