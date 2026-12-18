export type ProductStatus = 'DRAFT' | 'PENDING_APPROVAL' | 'CHANGES_REQUESTED' | 'APPROVED' | 'PUBLISHED' | 'REJECTED' | 'ARCHIVED'
export interface Category { id: string; name: string; slug: string; parentId?: string | null; status: 'ACTIVE' | 'INACTIVE' }
export interface Attribute { id: string; categoryId: string; name: string; valueType: 'TEXT' | 'NUMBER' | 'ENUM'; options: string[]; required: boolean; filterable: boolean }
export interface Spec { name: string; value: string }
export interface HistoryEntry { fromStatus?: string; toStatus: string; reason: string; changedBy: string; at: string }
export interface Product {
  id: string; sellerId: string; categoryId: string; title: string; description: string; status: ProductStatus; createdAt: string
  brand?: string; specifications: Spec[]; seo?: { slug: string; metaTitle?: string; metaDescription?: string }; attributes: Record<string, string>
  moderationRemarks?: string; taxClass?: string; minPrice?: number | null; ratingAvg: number; ratingCount: number; history: HistoryEntry[]; updatedAt?: string; version?: number
}
export interface Variant { id: string; productId: string; sku: string; attributes: Record<string, string>; status: 'ACTIVE' | 'INACTIVE' }
export interface Offer { id: string; variantId: string; productId: string; sellerId: string; price: number; currency: string; status: string }
export interface ImageView { id: string; primary: boolean; sortOrder: number }
export interface ProductView { product: Product; category?: Category | null; variants: { variant: Variant; offer?: Offer | null }[]; images: ImageView[]; attributeDefinitions: Attribute[] }
export interface ProductCard { id: string; title: string; brand?: string; categoryId: string; minPrice?: number | null; primaryImageId?: string | null; ratingAvg: number; ratingCount: number; sellerId: string; status: ProductStatus; createdAt: string }
export interface PageResult<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
export interface ProductInput { title: string; description: string; categoryId: string; brand?: string; specifications: Spec[]; attributes: Record<string, string>; metaTitle?: string; metaDescription?: string }
