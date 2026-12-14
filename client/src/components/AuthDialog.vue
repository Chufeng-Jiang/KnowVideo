<script setup>
import { ref } from 'vue'
const authPanel = ref(null)
const authForm = defineModel({ type: Object, required: true })
defineProps({
  authMode: String,
  authError: Boolean,
  authMessage: String,
  authLoading: Boolean,
  trapPanelFocus: Function,
})
const emit = defineEmits(['close', 'submit', 'switch'])
const closeAuthModal = () => emit('close')
const handleAuth = () => emit('submit')
const switchAuthMode = () => emit('switch')
</script>
<template>
  <div class="auth-backdrop" @click.self="closeAuthModal">
    <div
      ref="authPanel"
      class="auth-panel"
      role="dialog"
      aria-modal="true"
      aria-labelledby="auth-title"
      @keydown="trapPanelFocus($event, authPanel)"
    >
      <div class="auth-header">
        <h2 id="auth-title" class="auth-title">
          {{ authMode === 'login' ? 'Sign in' : 'Create an account' }}
        </h2>
        <button class="close-btn" @click="closeAuthModal" aria-label="Close sign-in dialog">
          ×
        </button>
      </div>
      <form class="auth-body" @submit.prevent="handleAuth">
        <div class="input-group">
          <label for="auth-username">Username</label>
          <input
            id="auth-username"
            v-model="authForm.username"
            type="text"
            placeholder="Enter your username"
            autocomplete="username"
            autofocus
          />
        </div>
        <div class="input-group">
          <label for="auth-password">Password</label>
          <input
            id="auth-password"
            v-model="authForm.password"
            type="password"
            placeholder="Enter your password"
            :autocomplete="authMode === 'login' ? 'current-password' : 'new-password'"
          />
        </div>
        <div class="input-group" v-if="authMode === 'register'">
          <label for="auth-nickname">Display name</label>
          <input
            id="auth-nickname"
            v-model="authForm.nickname"
            type="text"
            placeholder="Choose a display name"
            autocomplete="nickname"
          />
        </div>
        <div class="auth-action">
          <button type="submit" class="cyber-btn" :disabled="authLoading">
            <span v-if="!authLoading">{{ authMode === 'login' ? 'Sign in' : 'Sign up' }}</span>
            <span v-else>Processing request...</span>
          </button>
        </div>
        <div class="auth-toggle">
          <span class="toggle-text">{{
            authMode === 'login' ? 'No account?' : 'Already have an account?'
          }}</span>
          <button
            type="button"
            class="toggle-link"
            :disabled="authLoading"
            @click="switchAuthMode()"
          >
            {{ authMode === 'login' ? 'Sign up' : 'Sign in' }}
          </button>
        </div>
        <p
          v-if="authMessage"
          class="auth-msg"
          :class="{ error: authError }"
          :role="authError ? 'alert' : 'status'"
          aria-live="polite"
        >
          {{ authMessage }}
        </p>
      </form>
    </div>
  </div>
</template>
