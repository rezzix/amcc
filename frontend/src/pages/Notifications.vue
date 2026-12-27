<script setup lang="ts">
import { ref } from 'vue'
import { api, session } from '../api'
import { disable, enable, isIos, isOn, supported } from '../push'
import { useAction } from '../useAction'

const { busy, error, run } = useAction()
const available = supported()
const on = ref(isOn())
const denied = ref(available && Notification.permission === 'denied')
const test = ref<'' | 'testSent' | 'testFailed'>('')

const turnOn = () => run(async () => {
  on.value = await enable()
  denied.value = Notification.permission === 'denied'
})
const turnOff = () => run(async () => { await disable(); on.value = false; test.value = '' })
const sendTest = () => run(async () => {
  test.value = ''
  test.value = (await api<{ sent: boolean }>('POST', '/push/test')).sent ? 'testSent' : 'testFailed'
})
</script>

<template>
  <h1>{{ $t('push.title') }}</h1>
  <div class="card">
    <p>{{ $t(session.user?.role === 'ADMIN' ? 'push.introAdmin' : 'push.intro') }}</p>
    <p class="muted">{{ $t('push.privacy') }}</p>
    <p v-if="!available" class="notice urgent">{{ $t(isIos() ? 'push.ios' : 'push.unsupported') }}</p>
    <p v-else-if="denied" class="notice urgent">{{ $t('push.denied') }}</p>
    <template v-else-if="on">
      <p class="notice" role="status">{{ $t('push.on') }}</p>
      <div class="row">
        <button type="button" :disabled="busy" @click="sendTest">{{ $t('push.test') }}</button>
        <button type="button" class="quiet" :disabled="busy" @click="turnOff">{{ $t('push.disable') }}</button>
      </div>
      <p v-if="test" :class="test === 'testSent' ? 'muted' : 'alert'" role="status">{{ $t('push.' + test) }}</p>
    </template>
    <button v-else type="button" :disabled="busy" @click="turnOn">{{ $t('push.enable') }}</button>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
  </div>
</template>
