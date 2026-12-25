<script setup lang="ts">
import QRCode from 'qrcode'
import { nextTick, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, session, type User } from '../api'
import { useAction } from '../useAction'

interface Result { status: 'OK' | 'TOTP_REQUIRED' | 'TOTP_SETUP'; user: User | null; secret: string | null; uri: string | null }
const route = useRoute()
const router = useRouter()
const { busy, error, run } = useAction()
const email = ref('')
const password = ref('')
const code = ref('')
const step = ref<Result | null>(null)
const qr = ref('')
const codeInput = ref<HTMLInputElement>()

const submit = () => run(async () => {
  const r = await api<Result>('POST', '/auth/login', { email: email.value, password: password.value, code: code.value || null })
  if (r.status === 'OK') {
    session.user = r.user
    const next = String(route.query.suite ?? '')
    // Only paths inside the app: "//site" would be another website.
    await router.push(/^\/(?!\/)/.test(next) ? next : '/dossiers')
    return
  }
  if (r.uri) qr.value = await QRCode.toDataURL(r.uri, { width: 220, margin: 1 })
  step.value = r
  await nextTick()
  codeInput.value?.focus()
})
</script>

<template>
  <form class="card narrow" @submit.prevent="submit">
    <p class="muted">{{ $t('app.tagline') }}</p>
    <h1>{{ $t(step?.status === 'TOTP_SETUP' ? 'login.setupTitle' : 'login.title') }}</h1>
    <template v-if="!step">
      <label>{{ $t('login.email') }}<input v-model="email" type="email" autocomplete="username" required /></label>
      <label>{{ $t('login.password') }}<input v-model="password" type="password" autocomplete="current-password" required /></label>
    </template>
    <template v-else>
      <template v-if="step.status === 'TOTP_SETUP'">
        <p>{{ $t('login.setup') }}</p>
        <img :src="qr" alt="QR code" class="qr" />
        <p class="muted">{{ $t('login.manual') }} <code>{{ step.secret }}</code></p>
      </template>
      <p v-else class="muted">{{ $t('login.codeHelp') }}</p>
      <label>{{ $t('login.code') }}<input ref="codeInput" v-model="code" inputmode="numeric" autocomplete="one-time-code" maxlength="7" required /></label>
    </template>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <button :disabled="busy">{{ $t(step ? 'login.verify' : 'login.submit') }}</button>
    <RouterLink v-if="!step" to="/oubli">{{ $t('login.forgot') }}</RouterLink>
  </form>
</template>
