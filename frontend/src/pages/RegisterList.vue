<script setup lang="ts">
import { ref } from 'vue'
import { loadRegisters, type Register } from '../registers'
import { useAction } from '../useAction'

const { error, run } = useAction()
const registers = ref<Register[] | null>(null)
const load = () => run(async () => { registers.value = (await loadRegisters()).registers })
load()
</script>

<template>
  <RouterLink to="/registres">← {{ $t('records.back') }}</RouterLink>
  <div class="bar"><h1>{{ $t('registers.manage') }}</h1><RouterLink to="/registres/gerer/nouveau" class="button">{{ $t('registers.new') }}</RouterLink></div>
  <p v-if="error" class="alert" role="alert">{{ error }} <button class="link" @click="load">{{ $t('app.retry') }}</button></p>
  <p v-else-if="!registers" class="muted">{{ $t('app.loading') }}</p>
  <ul v-if="registers" class="list">
    <li v-for="r in registers" :key="r.id">
      <RouterLink :to="'/registres/gerer/' + r.id" class="card item">
        <span class="code">{{ r.prefix }}</span>
        <span class="grow"><strong>{{ r.name }}</strong><small class="muted">{{ $t('registers.fieldCount', r.fields.length) }} · {{ $t('registers.caseCount', r.count) }}</small></span>
      </RouterLink>
    </li>
  </ul>
</template>
