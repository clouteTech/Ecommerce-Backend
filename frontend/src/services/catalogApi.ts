import { api } from './apiClient'
import type { Attribute, Category, ImageView, Offer, PageResult, Product, ProductCard, ProductInput, ProductView, Variant } from '../types/catalog'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
export const inr = (n?: number | null) => (n == null ? '-' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(n))
export const publicImagePath = (productId: string, imageId: string) => `/api/catalog/products/${productId}/images/${imageId}/file`

export interface BrowseParams { q?: string; categoryId?: string; minPrice?: number; maxPrice?: number; brand?: string; sort?: string; page: number; size: number }

export const catalogApi = {
  // public
  categories: () => d(api.get<Category[]>('/api/catalog/categories')),
  brands: () => d(api.get<string[]>('/api/catalog/brands')),
  // Free-text queries use the search service (typo-tolerant, ranked); if it is down or empty, the catalogue's own filter answers.
  browse: async (params: BrowseParams): Promise<PageResult<ProductCard>> => {
    if (params.q) {
      try {
        const r = await d(api.get<PageResult<ProductCard>>('/api/search/products', { params }))
        if (r.total > 0) return r
      } catch { /* fall through to the catalogue */ }
    }
    return d(api.get<PageResult<ProductCard>>('/api/catalog/products', { params }))
  },
  suggest: (q: string) => d(api.get<string[]>('/api/search/suggest', { params: { q } })).catch(() => [] as string[]),
  detail: (id: string) => d(api.get<ProductView>(`/api/catalog/products/${id}`)),
  categoryAttributes: (id: string) => d(api.get<Attribute[]>(`/api/catalog/categories/${id}/attributes`)),
  // seller
  myStats: () => d(api.get<Record<string, number>>('/api/seller/products/stats')),
  myList: (params: { status: string; q: string; page: number; size: number }) => d(api.get<PageResult<ProductCard>>('/api/seller/products', { params })),
  myProduct: (id: string) => d(api.get<ProductView>(`/api/seller/products/${id}`)),
  create: (b: ProductInput) => d(api.post<Product>('/api/seller/products', b)),
  update: (id: string, b: ProductInput) => d(api.put<Product>(`/api/seller/products/${id}`, b)),
  addVariant: (id: string, b: { sku: string; attributes: Record<string, string> }) => d(api.post<Variant>(`/api/seller/products/${id}/variants`, b)),
  deleteVariant: (id: string, vid: string) => api.delete(`/api/seller/products/${id}/variants/${vid}`),
  setPrice: (id: string, vid: string, price: number) => d(api.put<Offer>(`/api/seller/products/${id}/variants/${vid}/price`, { price })),
  uploadImage: (id: string, file: File) => { const f = new FormData(); f.append('file', file); return d(api.post<ImageView>(`/api/seller/products/${id}/images`, f, { headers: { 'Content-Type': 'multipart/form-data' } })) },
  deleteImage: (id: string, iid: string) => api.delete(`/api/seller/products/${id}/images/${iid}`),
  setPrimary: (id: string, iid: string) => api.put(`/api/seller/products/${id}/images/${iid}/primary`),
  lifecycle: (id: string, action: 'submit' | 'publish' | 'unpublish' | 'archive') => d(api.post<Product>(`/api/seller/products/${id}/${action}`)),
  // admin
  adminStats: () => d(api.get<Record<string, number>>('/api/admin/products/stats')),
  adminList: (params: { status: string; q: string; page: number; size: number }) => d(api.get<PageResult<ProductCard>>('/api/admin/products', { params })),
  adminProduct: (id: string) => d(api.get<ProductView>(`/api/admin/products/${id}`)),
  decide: (id: string, b: { decision: 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED'; remarks?: string }) => d(api.post<Product>(`/api/admin/products/${id}/decision`, b)),
  setLive: (id: string, b: { live: boolean; reason: string }) => d(api.post<Product>(`/api/admin/products/${id}/live`, b)),
  staffSellers: () => d(api.get<{ sellerId: string; sellerCode: string; businessName: string }[]>('/api/admin/products/sellers')),
  staffProduct: (id: string) => d(api.get<ProductView>(`/api/admin/products/${id}`)),
  staffCreate: (sellerId: string, product: ProductInput) => d(api.post<Product>('/api/admin/products', { sellerId, product })),
  staffUpdate: (id: string, product: ProductInput) => d(api.put<Product>(`/api/admin/products/${id}`, product)),
  staffArchive: (id: string) => d(api.delete<Product>(`/api/admin/products/${id}`)),
  staffExport: () => d(api.get<Blob>('/api/admin/products/export', { responseType: 'blob' })),
  adminCategories: () => d(api.get<Category[]>('/api/admin/categories')),
  createCategory: (b: { name: string; parentId?: string }) => d(api.post<Category>('/api/admin/categories', b)),
  updateCategory: (id: string, b: { name: string; status: string }) => d(api.put<Category>(`/api/admin/categories/${id}`, b)),
  createAttribute: (b: { categoryId: string; name: string; valueType: string; options: string[]; required: boolean; filterable: boolean }) => d(api.post<Attribute>('/api/admin/attributes', b)),
  deleteAttribute: (id: string) => api.delete(`/api/admin/attributes/${id}`),
}
