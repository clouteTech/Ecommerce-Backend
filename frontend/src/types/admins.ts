export interface AdminProfile { id: string; adminCode: string; userId?: string; fullName: string; status: 'PENDING' | 'INVITED' | 'ACTIVE' | 'SUSPENDED'; createdByAdminId?: string; version: number; createdAt: string; updatedAt: string }
export interface AdminAssignment { id: string; adminId: string; scopeType: string; scopeValue: string; assignedByAdminId: string; revokedAt?: string; createdAt: string }
export interface StatusHistoryRow { id: string; adminId: string; fromStatus?: string; toStatus: string; reason: string; changedByAdminId: string; createdAt: string }
export interface InvitationRow { id: string; status: string; expiresAt: string; createdAt: string }
export interface AdminDetail { profile: AdminProfile; email?: string; username?: string; assignments: AdminAssignment[]; statusHistory: StatusHistoryRow[]; invitations: InvitationRow[] }
export interface AdminStats { active: number; invited: number; suspended: number; pending: number; pendingInvitations: number; recentActivity: StatusHistoryRow[] }
export interface AdminList { items: AdminProfile[]; page: number; size: number; total: number; totalPages: number }
export interface InvitationInfo { adminCode: string; fullName: string; email: string; expiresAt: string }
export interface MfaSetup { secret: string; otpauthUri: string }
export interface AdminMe { profile: AdminProfile; assignments: AdminAssignment[] }