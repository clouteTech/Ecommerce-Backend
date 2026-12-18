import { describe, it, expect } from 'vitest'
import { setAccessToken, getAccessToken } from '../services/apiClient'

describe('apiClient', () => {
  it('keeps the access token in memory only', () => {
    setAccessToken('abc')
    expect(getAccessToken()).toBe('abc')
    expect(localStorage.length).toBe(0)
  })
})
