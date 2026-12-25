<script setup lang="ts">
import { useRouter } from 'vue-router'
import { api, session } from './api'
import { useAction } from './useAction'

const router = useRouter()
const { run } = useAction()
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
      <RouterLink v-if="session.user.role === 'ADMIN'" to="/admin">{{ $t('app.admin') }}</RouterLink>
      <button class="link" @click="logout">{{ $t('app.logout') }}</button>
    </nav>
  </header>
  <main><RouterView :key="$route.path" /></main>
</template>
