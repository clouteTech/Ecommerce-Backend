export type SellerStatus = 'DRAFT' | 'UNDER_REVIEW' | 'APPROVED' | 'REJECTED' | 'RESUBMIT_REQUIRED' | 'SUSPENDED'
export type DocType = 'PAN' | 'GST' | 'ADDRESS_PROOF'
export interface SellerProfile { id: string; sellerCode: string; userId: string; businessName: string; status: SellerStatus; version: number; createdAt: string; updatedAt: string }
export interface KycDoc { id: string; documentType: DocType; originalName: string; status: 'PENDING' | 'VERIFIED' | 'REJECTED'; createdAt: string }
export interface BankView { id: string; accountHolder: string; bankName: string; ifsc: string; accountMasked: string; status: string }
export interface SellerHistory { id: string; fromStatus?: string; toStatus: string; reason: string; changedBy: string; createdAt: string }
export interface KycView { profile: SellerProfile; documents: KycDoc[]; bankAccount: BankView | null; history: SellerHistory[]; missing: string[] }
export interface SellerDetail { kyc: KycView; email?: string; username?: string }
export interface SellerList { items: SellerProfile[]; page: number; size: number; total: number; totalPages: number }
export type SellerStats = Record<'draft' | 'under_review' | 'approved' | 'rejected' | 'resubmit_required' | 'suspended', number>
