import { createRouter, createWebHistory } from 'vue-router'
import { getSavedUserId } from '../userSession'
import ChatView from '../views/ChatView.vue'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      name: 'home',
      component: ChatView,
      meta: { requiresUserId: true },
    },
    {
      path: '/login',
      name: 'login',
      component: () => import('../views/LoginView.vue'),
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
  if (to.name === 'login' && userId) return { name: 'home', replace: true }
})

export default router
