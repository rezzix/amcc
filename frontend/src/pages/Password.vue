<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { api, session } from '../api'
import { useAction } from '../useAction'

const { t } = useI18n()
const { busy, error, run } = useAction()
const token = location.hash.slice(1)
const password = ref('')
const repeat = ref('')
const done = ref(false)

async function submit() {
  if (password.value !== repeat.value) { error.value = t('password.mismatch'); return }
  done.value = await run(() => api('POST', '/auth/password', { token, password: password.value }))
  if (done.value) {
    session.user = null
    history.replaceState(history.state, '', location.pathname)
  }
}
</script>

<template>
  <form class="card narrow" @submit.prevent="submit">
    <h1>{{ $t('password.title') }}</h1>
    <p v-if="!token" class="alert">{{ $t('password.noToken') }}</p>
    <p v-else-if="done" class="notice" role="status">{{ $t('password.done') }}</p>
    <template v-else>
      <label>{{ $t('password.label') }}<input v-model="password" type="password" minlength="12" maxlength="72" autocomplete="new-password" required /></label>
      <p class="muted">{{ $t('password.help') }}</p>
      <label>{{ $t('password.repeat') }}<input v-model="repeat" type="password" autocomplete="new-password" required /></label>
      <p v-if="error" class="alert" role="alert">{{ error }}</p>
      <button :disabled="busy">{{ $t('password.submit') }}</button>
    </template>
    <RouterLink v-if="done || !token" to="/connexion">{{ $t('forgot.back') }}</RouterLink>
  </form>
</template>
