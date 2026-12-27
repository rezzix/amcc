<script setup lang="ts">
import { computed, ref } from 'vue'
import { api, session, type Item, type Status } from '../api'
import { formatDate, useAction } from '../useAction'

const admin = session.user?.role === 'ADMIN'
const { error, run } = useAction()
const items = ref<Item[] | null>(null)
const filter = ref<Status | ''>('')
const search = ref('')
const load = () => run(async () => { items.value = await api<Item[]>('GET', '/cases') })
load()

const statuses: Status[] = admin ? ['SUBMITTED', 'MORE_INFO', 'ANSWERED', 'CLOSED'] : ['DRAFT', 'SUBMITTED', 'MORE_INFO', 'ANSWERED', 'CLOSED']
const count = (s: Status) => items.value?.filter((i) => i.status === s).length ?? 0
const shown = computed(() => items.value?.filter((i) => (!filter.value || i.status === filter.value)
  && (i.code + ' ' + i.ownerName).toLowerCase().includes(search.value.trim().toLowerCase())) ?? [])
const target = (i: Item) => (i.status === 'DRAFT' ? `/dossiers/${i.id}/modifier` : `/dossiers/${i.id}`)
</script>

<template>
  <div class="bar">
    <h1>{{ $t(admin ? 'list.adminTitle' : 'list.title') }}</h1>
    <RouterLink v-if="!admin" to="/dossiers/nouveau" class="button">{{ $t('list.new') }}</RouterLink>
  </div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <p v-else-if="!items" class="muted">{{ $t('app.loading') }}</p>
  <div v-else-if="!items.length" class="card empty">
    <p>{{ $t('list.empty') }}</p>
    <p v-if="!admin" class="muted">{{ $t('list.emptyHelp') }}</p>
  </div>
  <template v-else>
    <input v-if="admin" v-model="search" type="search" :placeholder="$t('list.search')" :aria-label="$t('list.search')" />
    <div class="chips">
      <button type="button" class="chip" :aria-pressed="!filter" @click="filter = ''">{{ $t('list.all') }} {{ items.length }}</button>
      <button v-for="s in statuses" v-show="count(s)" :key="s" type="button" class="chip" :aria-pressed="filter === s" @click="filter = s">{{ $t('status.' + s) }} {{ count(s) }}</button>
    </div>
    <p v-if="!shown.length" class="muted">{{ $t('list.emptyFilter') }}</p>
    <ul class="list">
      <li v-for="i in shown" :key="i.id">
        <RouterLink :to="target(i)" class="card item">
          <span class="code">{{ i.code }}</span>
          <span class="grow">
            <strong class="clamp">{{ i.reason || '—' }}</strong>
            <small class="muted">
              <template v-if="admin">{{ i.ownerName }} · </template>
              <template v-if="i.ageYears !== null">{{ $t('list.years', { n: i.ageYears }) }} · </template>
              <template v-if="i.sex">{{ $t('sex.' + i.sex) }} · </template>{{ formatDate(i.submittedAt ?? i.createdAt) }}
            </small>
          </span>
          <span class="badges">
            <span v-if="i.unread" class="badge new">{{ $t('list.unread') }}</span>
            <span v-if="i.priority === 'HIGH'" class="badge high">{{ $t('priority.HIGH') }}</span>
            <span class="badge" :class="i.status">{{ $t('status.' + i.status) }}</span>
          </span>
        </RouterLink>
      </li>
    </ul>
  </template>
</template>
