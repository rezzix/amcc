<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api'
import { formatDate, useAction } from '../useAction'

interface Member { id: string; email: string; displayName: string; status: 'INVITED' | 'ACTIVE' | 'DISABLED'; caseCount: number }
interface Entry { at: string; who: string | null; action: string; detail: string | null }
type Tab = 'users' | 'settings' | 'log'

const { busy, error, run } = useAction()
const tab = ref<Tab>('users')
const members = ref<Member[] | null>(null)
const entries = ref<Entry[] | null>(null)
interface Settings { responseTime: string; retentionDays: number; aiModel: string; aiPrompt: string; maxPendingPerColleague: number; maxPendingTotal: number; digestFrequency: 'DAILY' | 'WEEKLY'; digestDay: number; digestTime: string; defaultAiModel: string; defaultAiPrompt: string }
const settings = ref<Settings | null>(null)
const name = ref('')
const email = ref('')
const sentTo = ref('')
const saved = ref(false)

const loadUsers = async () => { members.value = await api<Member[]>('GET', '/admin/users') }
function open(next: Tab) {
  tab.value = next
  run(async () => {
    if (next === 'users') await loadUsers()
    if (next === 'settings') settings.value = await api('GET', '/admin/settings')
    if (next === 'log') entries.value = await api<Entry[]>('GET', '/admin/log')
  })
}
open('users')

const invite = (to: string, displayName: string) => run(async () => {
  sentTo.value = ''
  await api('POST', '/admin/invitations', { email: to, displayName })
  sentTo.value = to
  await loadUsers()
})
const submitInvite = async () => { if (await invite(email.value, name.value)) name.value = email.value = '' }
const setActive = (m: Member, active: boolean) => run(async () => { await api('PUT', `/admin/users/${m.id}/active`, { active }); await loadUsers() })
const saveSettings = async () => { saved.value = await run(() => api('PUT', '/admin/settings', settings.value)) }
</script>

<template>
  <h1>{{ $t('admin.title') }}</h1>
  <div class="chips">
    <button v-for="k in (['users', 'settings', 'log'] as Tab[])" :key="k" type="button" class="chip" :aria-pressed="tab === k" :disabled="busy" @click="open(k)">{{ $t('admin.' + k) }}</button>
    <RouterLink to="/registres/gerer" class="button chip">{{ $t('registers.manage') }}</RouterLink>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }}</p>

  <div v-if="tab === 'users'" class="stack">
    <form class="card" @submit.prevent="submitInvite">
      <h2>{{ $t('admin.invite') }}</h2>
      <div class="grid">
        <label>{{ $t('admin.name') }}<input v-model="name" maxlength="100" placeholder="Dr …" required /></label>
        <label>{{ $t('admin.email') }}<input v-model="email" type="email" required /></label>
      </div>
      <p v-if="sentTo" class="notice" role="status">{{ $t('admin.sent', { email: sentTo }) }}</p>
      <button :disabled="busy">{{ $t('admin.send') }}</button>
    </form>
    <p v-if="members && !members.length" class="muted">{{ $t('admin.none') }}</p>
    <ul class="list">
      <li v-for="m in members" :key="m.id" class="card item">
        <span class="grow"><strong>{{ m.displayName }}</strong><small class="muted">{{ m.email }} · {{ $t('admin.count', m.caseCount) }}</small></span>
        <span class="badge" :class="m.status">{{ $t('userStatus.' + m.status) }}</span>
        <button v-if="m.status === 'INVITED'" type="button" class="link" :disabled="busy" @click="invite(m.email, m.displayName)">{{ $t('admin.resend') }}</button>
        <button type="button" class="link" :disabled="busy" @click="setActive(m, m.status === 'DISABLED')">{{ $t(m.status === 'DISABLED' ? 'admin.enable' : 'admin.disable') }}</button>
      </li>
    </ul>
  </div>

  <form v-if="tab === 'settings' && settings" class="card" @submit.prevent="saveSettings" @input="saved = false">
    <label>{{ $t('admin.responseTime') }}<input v-model="settings.responseTime" maxlength="300" required /></label>
    <label>{{ $t('admin.retention') }}<input v-model.number="settings.retentionDays" type="number" min="0" max="36500" step="1" required /></label>
    <p class="muted">{{ $t('admin.retentionHelp') }}</p>
    <h2>{{ $t('admin.limitsTitle') }}</h2>
    <div class="grid">
      <label>{{ $t('admin.maxMine') }}<input v-model.number="settings.maxPendingPerColleague" type="number" min="1" max="1000" step="1" required /></label>
      <label>{{ $t('admin.maxTotal') }}<input v-model.number="settings.maxPendingTotal" type="number" min="1" max="1000" step="1" required /></label>
    </div>
    <p class="muted">{{ $t('admin.limitsHelp') }}</p>
    <h2>{{ $t('admin.digestTitle') }}</h2>
    <div class="grid">
      <label>{{ $t('admin.digestFrequency') }}<select v-model="settings.digestFrequency"><option value="DAILY">{{ $t('admin.daily') }}</option><option value="WEEKLY">{{ $t('admin.weekly') }}</option></select></label>
      <label v-if="settings.digestFrequency === 'WEEKLY'">{{ $t('admin.digestDay') }}<select v-model.number="settings.digestDay"><option v-for="d in 7" :key="d" :value="d">{{ $t('day.' + d) }}</option></select></label>
      <label>{{ $t('admin.digestTime') }}<input v-model="settings.digestTime" type="time" required /></label>
    </div>
    <p class="muted">{{ $t('admin.digestHelp') }}</p>
    <h2>{{ $t('admin.aiTitle') }}</h2>
    <label>{{ $t('admin.aiModel') }}<input v-model="settings.aiModel" :placeholder="settings.defaultAiModel" maxlength="100" /></label>
    <p class="muted">{{ $t('admin.aiModelHelp', { model: settings.defaultAiModel }) }}</p>
    <label>{{ $t('admin.aiPrompt') }}<textarea v-model="settings.aiPrompt" :placeholder="settings.defaultAiPrompt" rows="14" maxlength="8000"></textarea></label>
    <p class="muted">{{ $t('admin.aiPromptHelp') }}</p>
    <p v-if="saved" class="notice" role="status">{{ $t('admin.saved') }}</p>
    <button :disabled="busy">{{ $t('admin.save') }}</button>
  </form>

  <div v-if="tab === 'log' && entries" class="card scroll">
    <p v-if="!entries.length" class="muted">{{ $t('admin.logEmpty') }}</p>
    <table v-else>
      <tbody>
        <tr v-for="(e, i) in entries" :key="i"><td class="muted">{{ formatDate(e.at) }}</td><td>{{ e.who ?? $t('admin.system') }}</td><td>{{ $t('action.' + e.action) }}</td><td>{{ e.detail }}</td></tr>
      </tbody>
    </table>
  </div>
</template>
