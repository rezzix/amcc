<script setup lang="ts">
import { ref } from 'vue'

defineProps<{ label: string; confirm: string; disabled?: boolean }>()
defineEmits<{ confirmed: [] }>()
const asking = ref(false)
</script>

<template>
  <button v-if="!asking" type="button" class="danger quiet" :disabled="disabled" @click="asking = true">{{ label }}</button>
  <span v-else class="row">
    <button type="button" class="danger" :disabled="disabled" @click="$emit('confirmed')">{{ confirm }}</button>
    <button type="button" class="quiet" @click="asking = false">{{ $t('app.cancel') }}</button>
  </span>
</template>
