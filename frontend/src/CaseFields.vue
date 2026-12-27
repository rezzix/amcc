<script setup lang="ts">
import type { Field } from './api'

const props = defineProps<{ fields: Field[]; clinical: Record<string, string> }>()

const checks = (key: string) => (props.clinical[key] ? props.clinical[key].split('; ') : [])
function toggle(key: string, option: string) {
  const list = checks(key)
  props.clinical[key] = (list.includes(option) ? list.filter((o) => o !== option) : [...list, option]).join('; ')
}
</script>

<template>
  <template v-for="f in fields" :key="f.key">
    <fieldset v-if="f.type === 'checks'">
      <legend>{{ f.label }}</legend>
      <label v-for="o in f.options" :key="o" class="check"><input type="checkbox" :checked="checks(f.key).includes(o)" @change="toggle(f.key, o)" />{{ o }}</label>
    </fieldset>
    <label v-else>{{ f.label }}
      <textarea v-if="f.type === 'textarea'" v-model="clinical[f.key]" rows="2" maxlength="5000" :placeholder="f.hint" :required="f.required" />
      <input v-else v-model="clinical[f.key]" maxlength="5000" :placeholder="f.hint" :required="f.required" />
    </label>
  </template>
</template>
