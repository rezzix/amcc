<script setup lang="ts">
import { watch } from 'vue'
import { useRouter } from 'vue-router'
import { api, session } from './api'
import { refresh } from './push'
import { useAction } from './useAction'

const router = useRouter()
const { run } = useAction()
watch(() => session.user?.id, (id) => { if (id) refresh() }, { immediate: true })
const logout = () => run(async () => {
  await api('POST', '/auth/logout')
  session.user = null
  router.push('/connexion')
})
</script>

<template>
  <header class="top">
    <RouterLink to="/dossiers" class="brand">AMCC</RouterLink>
    <nav v-if="session.user">
      <RouterLink to="/dossiers">{{ $t('app.cases') }}</RouterLink>
      <RouterLink v-if="session.user.role === 'ADMIN'" to="/patients">{{ $t('patients.title') }}</RouterLink>
      <RouterLink v-if="session.user.role === 'ADMIN'" to="/admin">{{ $t('app.admin') }}</RouterLink>
      <RouterLink to="/notifications">{{ $t('push.title') }}</RouterLink>
      <button class="link" @click="logout">{{ $t('app.logout') }}</button>
    </nav>
  </header>
  <main><RouterView :key="$route.path" /></main>
</template>
