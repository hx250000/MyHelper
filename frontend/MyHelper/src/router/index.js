import { createRouter, createWebHistory } from 'vue-router'
import { getSavedUserId } from '../userSession'
import ChatView from '../views/ChatView.vue'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      redirect: { name: 'chat' },
    },
    {
      path: '/chat',
      name: 'chat',
      component: ChatView,
      meta: { requiresUserId: true },
    },
    {
      path: '/knowledge',
      name: 'knowledge',
      component: () => import('../views/KnowledgeView.vue'),
      meta: { requiresUserId: true },
    },
    {
      path: '/knowledge/preview',
      name: 'knowledge-preview',
      component: () => import('../views/KnowledgePreviewView.vue'),
      meta: { requiresUserId: true },
      props: (route) => ({
        filename: typeof route.query.filename === 'string' ? route.query.filename : '',
        library: route.query.library === 'public' ? 'public' : 'personal',
      }),
    },
    {
      path: '/login',
      name: 'login',
      component: () => import('../views/LoginView.vue'),
      meta: { guestOnly: true },
    },
    {
      path: '/register',
      name: 'register',
      component: () => import('../views/RegisterView.vue'),
      meta: { guestOnly: true },
    },
    {
      path: '/about',
      name: 'about',
      // route level code-splitting
      // this generates a separate chunk (About.[hash].js) for this route
      // which is lazy-loaded when the route is visited.
      component: () => import('../views/AboutView.vue'),
    },
  ],
})

router.beforeEach((to) => {
  const userId = getSavedUserId()
  if (to.meta.requiresUserId && !userId) return { name: 'login', replace: true }
  if (to.meta.guestOnly && userId) return { name: 'chat', replace: true }
})

export default router
