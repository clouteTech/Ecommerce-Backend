export interface RoleView { id: string; code: string; name: string; system: boolean; status: string; permissions: string[]; description?: string | null; createdAt?: string; updatedAt?: string; version?: number }
export interface UserRoleView { assignmentId: string; roleId: string; code: string; name: string; status: string; assignedBy: string; assignedAt: string }
export interface EffectivePermission { code: string; name: string; resource: string; action: string; viaRoles: string[] }
export interface EffectiveAccess { userId: string; roles: string[]; permissions: EffectivePermission[] }
export interface PermissionView { id: string; code: string; description: string; superAdminOnly: boolean; name: string; resource: string; action: string; status: string; system: boolean; createdAt?: string }
export interface AssignmentView { id: string; userId: string; roleId: string; roleCode: string; assignedBy: string; approvedBy?: string; assignedAt: string; revokedAt?: string }
export interface PolicyView { id: string; code: string; permissionCode: string; effect: 'ALLOW' | 'DENY'; condition: Record<string, unknown>; priority: number; status: string; version: number; updatedAt: string }
export interface AuditView { id: string; actorUserId: string; changeType: string; roleId?: string; permissionId?: string; targetUserId?: string; before?: Record<string, unknown>; after?: Record<string, unknown>; createdAt: string }
export interface PageView<T> { items: T[]; page: number; size: number; total: number }
export interface UserRow { id: string; username: string; email: string; phone?: string; userType: string; status: string; createdAt: string; lockedUntil?: string }
export interface MyAccess { userId: string; roles: string[]; permissions: string[] }