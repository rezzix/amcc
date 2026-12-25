<script setup lang="ts">
import { ref } from 'vue'
import { api } from '../api'
import { useAction } from '../useAction'

const { busy, error, run } = useAction()
const email = ref('')
const sent = ref(false)
const submit = async () => { sent.value = await run(() => api('POST', '/auth/forgot', { email: email.value })) }
</script>

<template>
  <form class="card narrow" @submit.prevent="submit">
    <h1>{{ $t('forgot.title') }}</h1>
    <p v-if="sent" class="notice" role="status">{{ $t('forgot.sent') }}</p>
    <template v-else>
      <p class="muted">{{ $t('forgot.help') }}</p>
      <label>{{ $t('login.email') }}<input v-model="email" type="email" autocomplete="username" required /></label>
      <p v-if="error" class="alert" role="alert">{{ error }}</p>
      <button :disabled="busy">{{ $t('forgot.submit') }}</button>
    </template>
    <RouterLink to="/connexion">{{ $t('forgot.back') }}</RouterLink>
  </form>
</template>
