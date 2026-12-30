import { createApp } from 'vue'
import { createI18n } from 'vue-i18n'
import { createRouter, createWebHistory } from 'vue-router'
import { loadSession, session, setExpiredHandler } from './api'
import App from './App.vue'
import fr from './fr'
import './style.css'

const router = createRouter({
  history: createWebHistory(),
  scrollBehavior: (_to, _from, saved) => saved ?? { top: 0 },
  routes: [
    { path: '/', redirect: '/dossiers' },
    { path: '/connexion', component: () => import('./pages/Login.vue'), meta: { open: true } },
    { path: '/oubli', component: () => import('./pages/Forgot.vue'), meta: { open: true } },
    { path: '/mot-de-passe', component: () => import('./pages/Password.vue'), meta: { open: true } },
    { path: '/dossiers', component: () => import('./pages/CaseList.vue') },
    { path: '/dossiers/nouveau', component: () => import('./pages/CaseEdit.vue') },
    { path: '/dossiers/:id', component: () => import('./pages/CaseView.vue') },
    { path: '/dossiers/:id/modifier', component: () => import('./pages/CaseEdit.vue') },
    { path: '/admin', component: () => import('./pages/Admin.vue'), meta: { admin: true } },
    { path: '/registres', component: () => import('./pages/RecordList.vue'), meta: { admin: true } },
    { path: '/registres/importer', component: () => import('./pages/RecordImport.vue'), meta: { admin: true } },
    { path: '/registres/gerer', component: () => import('./pages/RegisterList.vue'), meta: { admin: true } },
    { path: '/registres/gerer/:id', component: () => import('./pages/RegisterEdit.vue'), meta: { admin: true } },
    { path: '/registres/:id', component: () => import('./pages/RecordView.vue'), meta: { admin: true } },
    { path: '/notifications', component: () => import('./pages/Notifications.vue') },
    { path: '/:rest(.*)', redirect: '/dossiers' },
  ],
})

router.beforeEach(async (to) => {
  if (!session.ready) {
    try { await loadSession() } catch { /* offline: pages show their own error */ }
  }
  if (!to.meta.open && !session.user) return { path: '/connexion', query: { suite: to.fullPath } }
  if (to.path === '/connexion' && session.user) return '/dossiers'
  if (to.meta.admin && session.user?.role !== 'ADMIN') return '/dossiers'
})
setExpiredHandler(() => router.push({ path: '/connexion', query: { suite: router.currentRoute.value.fullPath } }))

createApp(App)
  .use(createI18n({ legacy: false, locale: 'fr', messages: { fr } }))
  .use(router)
  .mount('#app')
