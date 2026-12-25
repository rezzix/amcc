<script setup lang="ts">
import { computed } from 'vue'

// Shows the few Markdown marks AI models use. Everything is rendered as text, never as HTML.
const props = defineProps<{ text: string }>()
const lines = computed(() => props.text.split('\n').filter((l) => l.trim()).map((line) => {
  const heading = line.match(/^#{1,6}\s+(.*)/)
  const bullet = line.match(/^\s*(?:[-*•]|\d+\.)\s+(.*)/)
  const content = heading?.[1] ?? bullet?.[1] ?? line
  const parts = content.split(/\*\*(.+?)\*\*/).map((s, i) => ({ s, bold: i % 2 === 1 }))
  return { kind: heading ? 'h' : bullet ? 'b' : 'p', parts }
}))
</script>

<template>
  <div class="rich">
    <component :is="l.kind === 'h' ? 'h3' : 'p'" v-for="(l, i) in lines" :key="i" :class="{ bullet: l.kind === 'b' }">
      <template v-for="(p, j) in l.parts" :key="j"><strong v-if="p.bold">{{ p.s }}</strong><template v-else>{{ p.s }}</template></template>
    </component>
  </div>
</template>
