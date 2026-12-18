export type UserType = 'SUPER_ADMIN' | 'ADMIN' | 'SELLER' | 'CUSTOMER'

export interface User {
  id: string
  username: string
  email: string
  userType: UserType
  status: string
  roles: string[]
}

export interface AuthResponse {
  mfaRequired: boolean
  challengeId?: string
  accessToken?: string
  expiresIn?: number
  user?: User
}

export interface ChallengeResponse { challengeId: string; expiresInSeconds: number }
export interface SessionView { id: string; createdAt: string; lastUsedAt: string; expiresAt: string }