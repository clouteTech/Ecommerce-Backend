import { api } from './apiClient'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export interface CustomerProfile { id: string; userId: string; fullName: string; phone?: string | null; status: 'ACTIVE' | 'SUSPENDED' | 'CLOSED'; createdAt: string; updatedAt: string }
export interface Address { id: string; label: string; recipientName: string; phone: string; line1: string; line2?: string | null; city: string; state: string; postalCode: string; country: string; defaultAddress: boolean }
export interface AddressInput { label: string; recipientName: string; phone: string; line1: string; line2?: string; city: string; state: string; postalCode: string; makeDefault: boolean }
export interface Preferences { marketingEmail: boolean; orderUpdates: boolean; priceAlerts: boolean; language: string }
export interface ActivityRow { id: string; action: string; detail: string; createdAt: string }
export interface WishlistEntry { productId: string; product?: { id: string; title: string; brand?: string; status: string; minPrice?: number | null; primaryImageId?: string | null } | null; addedAt: string }
export interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface CustomerDetail { profile: CustomerProfile; email?: string; username?: string; accountStatus?: string; addresses: Address[]; wishlistCount: number; activity: ActivityRow[] }

export const customerApi = {
  profile: () => d(api.get<CustomerProfile>('/api/customer/profile')),
  updateProfile: (b: { fullName: string; phone?: string }) => d(api.put<CustomerProfile>('/api/customer/profile', b)),
  preferences: () => d(api.get<Preferences>('/api/customer/preferences')),
  updatePreferences: (b: Preferences) => d(api.put<Preferences>('/api/customer/preferences', b)),
  activity: (page: number) => d(api.get<Paged<ActivityRow>>('/api/customer/activity', { params: { page, size: 10 } })),
  addresses: () => d(api.get<Address[]>('/api/customer/addresses')),
  addAddress: (b: AddressInput) => d(api.post<Address>('/api/customer/addresses', b)),
  updateAddress: (id: string, b: AddressInput) => d(api.put<Address>(`/api/customer/addresses/${id}`, b)),
  deleteAddress: (id: string) => api.delete(`/api/customer/addresses/${id}`),
  wishlist: () => d(api.get<WishlistEntry[]>('/api/customer/wishlist')),
  wishlistIds: () => d(api.get<string[]>('/api/customer/wishlist/ids')),
  addWish: (productId: string) => d(api.post('/api/customer/wishlist', { productId })),
  removeWish: (productId: string) => api.delete(`/api/customer/wishlist/${productId}`),
  // admin
  adminList: (params: { status: string; q: string; page: number; size: number }) => d(api.get<Paged<CustomerProfile>>('/api/admin/customers', { params })),
  adminStats: () => d(api.get<{ active: number; suspended: number; closed: number; total: number }>('/api/admin/customers/stats')),
  adminDetail: (id: string) => d(api.get<CustomerDetail>(`/api/admin/customers/${id}`)),
  adminSetStatus: (id: string, b: { status: string; reason: string }) => d(api.patch<CustomerProfile>(`/api/admin/customers/${id}/status`, b)),
}
