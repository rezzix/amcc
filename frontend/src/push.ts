import { api, session } from './api'

/** Remembers who turned notifications on in this browser, so a shared computer does not enable them for someone else. */
const OWNER = 'amcc-push-user'

export const supported = () => 'serviceWorker' in navigator && 'PushManager' in window && 'Notification' in window
export const isIos = () => /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
export const isOn = () => supported() && Notification.permission === 'granted' && !!session.user && localStorage.getItem(OWNER) === session.user.id

async function register() {
  const { key } = await api<{ key: string }>('GET', '/push/key')
  const wanted = Uint8Array.from(atob(key.replace(/-/g, '+').replace(/_/g, '/')), (c) => c.charCodeAt(0))
  await navigator.serviceWorker.register('/sw.js')
  const { pushManager } = await navigator.serviceWorker.ready
  let sub = await pushManager.getSubscription()
  const current = sub?.options.applicationServerKey
  if (sub && current && String(new Uint8Array(current)) !== String(wanted)) { await sub.unsubscribe(); sub = null }
  sub ??= await pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: wanted })
  const { endpoint, keys } = sub.toJSON()
  await api('POST', '/push/subscribe', { endpoint, p256dh: keys?.p256dh, auth: keys?.auth })
}

/** Returns false if the person refused. Must be called from a tap: iPhones require it. */
export async function enable(): Promise<boolean> {
  if (await Notification.requestPermission() !== 'granted') return false
  await register()
  localStorage.setItem(OWNER, session.user!.id)
  return true
}

export async function disable() {
  const sub = await (await navigator.serviceWorker.getRegistration('/'))?.pushManager.getSubscription()
  if (sub) {
    await api('POST', '/push/unsubscribe', { endpoint: sub.endpoint })
    await sub.unsubscribe()
  }
  localStorage.removeItem(OWNER)
}

/** Phones sometimes replace their registration: send the current one each time the app opens. */
export async function refresh() {
  if (isOn()) await register().catch(() => { /* retried next time; emails cover the gap */ })
}
