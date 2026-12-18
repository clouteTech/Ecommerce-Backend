import { createSlice, type PayloadAction } from '@reduxjs/toolkit'
import type { User } from '../types/auth'

export interface AuthState { user: User | null; ready: boolean }
const initialState: AuthState = { user: null, ready: false }

const slice = createSlice({
  name: 'auth',
  initialState,
  reducers: {
    setSession(state, a: PayloadAction<User>) { state.user = a.payload; state.ready = true },
    clearSession(state) { state.user = null; state.ready = true },
  },
})
export const { setSession, clearSession } = slice.actions
export default slice.reducer