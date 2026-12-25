import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { ApiError } from './api'

/** Runs one request at a time and turns failures into a readable message. */
export function useAction() {
  const { t } = useI18n()
  const busy = ref(false)
  const error = ref('')
  async function run(f: () => Promise<unknown>): Promise<boolean> {
    if (busy.value) return false
    busy.value = true
    error.value = ''
    try {
      await f()
      return true
    } catch (e) {
      error.value = e instanceof ApiError ? e.message || t(e.status === 0 ? 'app.networkError' : 'app.error') : t('app.error')
      return false
    } finally {
      busy.value = false
    }
  }
  return { busy, error, run }
}

export const formatDate = (iso: string) => new Date(iso).toLocaleString('fr-FR', { dateStyle: 'medium', timeStyle: 'short' })
