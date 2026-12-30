<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import ConfirmButton from '../ConfirmButton.vue'
import { loadRegisters, sections, type Attribute, type Register } from '../registers'
import { useAction } from '../useAction'

interface Item { key: number; id: string | null; label: string; choices: string; open: boolean }
interface Group { key: number; title: string; items: Item[]; adding: string }

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { busy, error, run } = useAction()
const isNew = route.params.id === 'nouveau'
const registers = ref<Register[]>([])
const attributes = ref<Attribute[]>([])
const count = ref(0)
const name = ref('')
const prefix = ref('')
const groups = ref<Group[]>([])
const ready = ref(false)
const initial = ref('')
let keys = 0

const load = () => run(async () => {
  const all = await loadRegisters()
  registers.value = all.registers
  attributes.value = all.attributes
  const r = all.registers.find((x) => x.id === route.params.id)
  if (!r && !isNew) { await router.replace('/registres/gerer'); return }
  name.value = r?.name ?? ''
  prefix.value = r?.prefix ?? ''
  count.value = r?.count ?? 0
  groups.value = sections(r?.fields ?? []).map((s) => ({ key: ++keys, title: s.title, adding: '', items: s.fields.map((f) => ({ key: ++keys, id: f.id, label: f.label, choices: f.choices, open: false })) }))
  if (isNew) addGroup()
  ready.value = true
  initial.value = JSON.stringify(body())
})
load()
const body = () => ({ name: name.value, prefix: prefix.value, fields: groups.value.flatMap((g) => g.items.map((i) => ({ id: i.id, label: i.label, choices: i.choices, section: g.title }))) })
const dirty = computed(() => ready.value && JSON.stringify(body()) !== initial.value)

const same = (a: string, b: string) => a.trim().localeCompare(b.trim(), 'fr', { sensitivity: 'base' }) === 0
const used = computed(() => new Set(groups.value.flatMap((g) => g.items.map((i) => i.id))))
const free = computed(() => attributes.value.filter((a) => !used.value.has(a.id)))
const elsewhere = (id: string | null) => (id ? registers.value.filter((r) => r.id !== route.params.id && r.fields.some((f) => f.id === id)).map((r) => r.name) : [])

function addGroup() { groups.value.push({ key: ++keys, title: '', items: [], adding: '' }) }
/** An existing name links the shared field; any other name creates a field. */
function addField(g: Group) {
  const label = g.adding.trim()
  if (!label) return
  error.value = ''
  if (groups.value.some((x) => x.items.some((i) => same(i.label, label)))) { error.value = t('registers.already', { label }); return }
  const a = free.value.find((x) => same(x.label, label))
  g.items.push({ key: ++keys, id: a?.id ?? null, label: a?.label ?? label, choices: a?.choices ?? '', open: false })
  g.adding = ''
}
function move<T>(list: T[], i: number, by: number) {
  const [x] = list.splice(i, 1)
  list.splice(i + by, 0, x)
}
function changeGroup(from: Group, item: Item, key: number) {
  from.items.splice(from.items.indexOf(item), 1)
  groups.value.find((g) => g.key === key)!.items.push(item)
}
const save = () => run(async () => {
  await api(isNew ? 'POST' : 'PUT', '/admin/registers' + (isNew ? '' : '/' + route.params.id), body())
  ready.value = false // saved: leaving needs no confirmation
  await router.push('/registres/gerer')
})
const remove = () => run(async () => { await api('DELETE', '/admin/registers/' + route.params.id); ready.value = false; await router.push('/registres/gerer') })

const warn = (e: BeforeUnloadEvent) => { if (dirty.value) e.preventDefault() }
onMounted(() => addEventListener('beforeunload', warn))
onBeforeUnmount(() => removeEventListener('beforeunload', warn))
onBeforeRouteLeave((to) => !dirty.value || to.path === '/connexion' || confirm(t('edit.leave')))
</script>

<template>
  <RouterLink to="/registres/gerer">← {{ $t('registers.manage') }}</RouterLink>
  <h1>{{ isNew ? $t('registers.new') : name }}</h1>
  <p v-if="!ready && !error" class="muted">{{ $t('app.loading') }}</p>
  <p v-if="error && !ready" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <form v-if="ready" class="stack" @submit.prevent="save">
    <section class="card">
      <div class="grid">
        <label>{{ $t('registers.name') }}<input v-model.trim="name" maxlength="60" required /></label>
        <label>{{ $t('registers.prefix') }}<input v-model.trim="prefix" maxlength="4" pattern="[a-z]{1,4}" :title="$t('registers.prefixHelp')" :disabled="count > 0" autocapitalize="none" autocomplete="off" required /></label>
      </div>
      <p class="muted">{{ count ? $t('registers.prefixLocked') : $t('registers.prefixHelp') }}</p>
      <p class="muted">{{ $t('registers.help') }}</p>
    </section>
    <datalist id="library"><option v-for="a in free" :key="a.id" :value="a.label" /></datalist>
    <section v-for="(g, gi) in groups" :key="g.key" class="card">
      <div class="row nowrap">
        <input v-model="g.title" class="heading" maxlength="100" :placeholder="$t('registers.section')" :aria-label="$t('registers.section')" required />
        <button type="button" class="quiet small-button" :disabled="!gi" :aria-label="$t('registers.up', { label: g.title })" @click="move(groups, gi, -1)">↑</button>
        <button type="button" class="quiet small-button" :disabled="gi === groups.length - 1" :aria-label="$t('registers.down', { label: g.title })" @click="move(groups, gi, 1)">↓</button>
      </div>
      <ul class="list tight">
        <li v-for="(f, i) in g.items" :key="f.key">
          <div class="row nowrap">
            <button type="button" class="link name" :aria-expanded="f.open" @click="f.open = !f.open">{{ f.label || '—' }}</button>
            <span v-if="elsewhere(f.id).length" class="badge">{{ $t('registers.shared') }}</span>
            <button type="button" class="quiet small-button" :disabled="!i" :aria-label="$t('registers.up', { label: f.label })" @click="move(g.items, i, -1)">↑</button>
            <button type="button" class="quiet small-button" :disabled="i === g.items.length - 1" :aria-label="$t('registers.down', { label: f.label })" @click="move(g.items, i, 1)">↓</button>
          </div>
          <div v-if="f.open" class="stack field">
            <p v-if="elsewhere(f.id).length" class="notice">{{ $t('registers.sharedWith', { list: elsewhere(f.id).join(', ') }) }}</p>
            <label>{{ $t('registers.label') }}<input v-model="f.label" maxlength="100" required /></label>
            <label>{{ $t('registers.choices') }}<input v-model="f.choices" maxlength="1000" :placeholder="$t('registers.choicesExample')" /></label>
            <label v-if="groups.length > 1">{{ $t('registers.section') }}<select :value="g.key" @change="changeGroup(g, f, Number(($event.target as HTMLSelectElement).value))"><option v-for="(x, xi) in groups" :key="x.key" :value="x.key">{{ x.title || $t('registers.untitled', { n: xi + 1 }) }}</option></select></label>
            <button type="button" class="danger quiet start" @click="g.items.splice(i, 1)">{{ $t('registers.remove') }}</button>
          </div>
        </li>
      </ul>
      <div class="row nowrap">
        <input v-model="g.adding" list="library" maxlength="100" :placeholder="$t('registers.addField')" :aria-label="$t('registers.addField')" autocomplete="off" @keydown.enter.prevent="addField(g)" />
        <button type="button" class="quiet" :disabled="!g.adding.trim()" @click="addField(g)">{{ $t('registers.add') }}</button>
      </div>
      <button v-if="!g.items.length" type="button" class="danger quiet" @click="groups.splice(gi, 1)">{{ $t('registers.removeSection') }}</button>
    </section>
    <button type="button" class="quiet start" @click="addGroup">{{ $t('registers.addSection') }}</button>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <div class="row actions">
      <button :disabled="busy">{{ $t('edit.save') }}</button>
      <RouterLink to="/registres/gerer" class="button quiet">{{ $t('app.cancel') }}</RouterLink>
      <ConfirmButton v-if="!isNew && !count" :label="$t('registers.delete')" :confirm="$t('view.confirmDelete')" :disabled="busy" @confirmed="remove" />
    </div>
  </form>
</template>
