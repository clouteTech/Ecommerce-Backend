import type { UserType } from '../types/auth'

export const homeFor = (t: UserType): string =>
  ({ SUPER_ADMIN: '/super-admin', ADMIN: '/admin', SELLER: '/seller', CUSTOMER: '/customer' })[t]

export const roleLabel = (t: UserType): string =>
  ({ SUPER_ADMIN: 'Super Admin', ADMIN: 'Admin', SELLER: 'Seller', CUSTOMER: 'Customer' })[t]