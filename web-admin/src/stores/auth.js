import { defineStore } from 'pinia'
import http from '../utils/http'

export const useAuthStore = defineStore('auth', {
  state: () => ({ username: localStorage.getItem('username') || '' }),
  actions: {
    async login(username, password) {
      const data = await http.post('/api/admin/login', { username, password })
      localStorage.setItem('token', data.data.token)
      localStorage.setItem('username', data.data.username)
      this.username = data.data.username
    },
    logout() {
      localStorage.removeItem('token')
      localStorage.removeItem('username')
      this.username = ''
    }
  }
})
