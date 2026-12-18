import { api } from './apiClient'
import type { AssignmentView, AuditView, EffectiveAccess, MyAccess, PageView, PermissionView, PolicyView, RoleView, UserRoleView, UserRow } from '../types/admin'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)

export const adminApi = {
  myAccess: () => d(api.get<MyAccess>('/api/authz/me')),
  roles: () => d(api.get<RoleView[]>('/api/super-admin/roles')),
  createRole: (b: { code: string; name: string; description?: string }) => d(api.post<RoleView>('/api/super-admin/roles', b)),
  updateRole: (id: string, b: { name: string; status: string; description?: string; version?: number }) => d(api.put<RoleView>(`/api/super-admin/roles/${id}`, b)),
  deactivateRole: (id: string) => api.delete(`/api/super-admin/roles/${id}`),
  setRolePermissions: (id: string, permissionCodes: string[]) => d(api.put<RoleView>(`/api/super-admin/roles/${id}/permissions`, { permissionCodes })),
  permissions: () => d(api.get<PermissionView[]>('/api/super-admin/permissions')),
  createPermission: (b: { code: string; description: string; superAdminOnly: boolean; name?: string; resource?: string; action?: string }) => d(api.post<PermissionView>('/api/super-admin/permissions', b)),
  updatePermission: (id: string, b: { description: string; name?: string; resource?: string; action?: string }) => d(api.put<PermissionView>(`/api/super-admin/permissions/${id}`, b)),
  setPermissionStatus: (id: string, status: 'ACTIVE' | 'INACTIVE') => d(api.put<PermissionView>(`/api/super-admin/permissions/${id}/status`, { status })),
  permissionRoles: (id: string) => d(api.get<RoleView[]>(`/api/super-admin/permissions/${id}/roles`)),
  userRoles: (userId: string) => d(api.get<UserRoleView[]>(`/api/super-admin/users/${userId}/roles`)),
  replaceUserRoles: (userId: string, roleIds: string[]) => d(api.put<UserRoleView[]>(`/api/super-admin/users/${userId}/roles`, { roleIds })),
  effectivePermissions: (userId: string) => d(api.get<EffectiveAccess>(`/api/super-admin/users/${userId}/effective-permissions`)),
  assignments: (params: { userId?: string; activeOnly: boolean; page: number; size: number }) => d(api.get<PageView<AssignmentView>>('/api/super-admin/role-assignments', { params })),
  assign: (b: { userId: string; roleId: string }) => d(api.post<AssignmentView>('/api/super-admin/role-assignments', b)),
  revoke: (id: string) => api.delete(`/api/super-admin/role-assignments/${id}`),
  policies: () => d(api.get<PolicyView[]>('/api/super-admin/policies')),
  createPolicy: (b: { code: string; permissionCode: string; effect: string; condition: Record<string, unknown>; priority: number }) => d(api.post<PolicyView>('/api/super-admin/policies', b)),
  updatePolicy: (id: string, b: { effect: string; condition: Record<string, unknown>; priority: number; status: string }) => d(api.put<PolicyView>(`/api/super-admin/policies/${id}`, b)),
  audit: (page: number, size: number) => d(api.get<PageView<AuditView>>('/api/super-admin/permission-audit', { params: { page, size } })),
  users: (params: { q: string; type: string; status: string; page: number; size: number }) => d(api.get<PageView<UserRow>>('/api/admin/users', { params })),
  setUserStatus: (id: string, status: 'ACTIVE' | 'SUSPENDED') => d(api.patch<UserRow>(`/api/admin/users/${id}/status`, { status })),
}