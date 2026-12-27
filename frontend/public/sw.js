// Shows notifications when the app is closed. Nothing is cached: cases stay on the server.
self.addEventListener('push', (event) => {
  let n = {}
  try { n = event.data.json() } catch { /* a notification must still be shown */ }
  event.waitUntil(self.registration.showNotification(n.title || 'AMCC', {
    body: n.body || '', icon: '/icon-192.png', tag: n.url, renotify: !!n.url, lang: 'fr', data: { url: n.url || '/dossiers' },
  }))
})

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const url = new URL(event.notification.data.url, self.location.origin).href
  event.waitUntil(self.clients.matchAll({ type: 'window' }).then((tabs) => {
    const open = tabs.find((t) => t.url === url)
    return open ? open.focus() : self.clients.openWindow(url)
  }))
})
