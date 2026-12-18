import type { UserType } from '../types/auth'

/** anyOf: the page is shown only when the user holds one of these permissions (the backend enforces it regardless). */
export interface NavItem { to: string; label: string; end?: boolean; anyOf?: string[] }

// Menu entries are added here as each feature module is delivered; every entry maps to a real page.
const common: NavItem[] = [{ to: '/notifications', label: 'Notifications' }, { to: '/account/security', label: 'Account security' }]

export const navFor = (t: UserType): NavItem[] => {
  switch (t) {
    case 'SUPER_ADMIN': return [
      { to: '/super-admin', label: 'Dashboard', end: true },
      { to: '/super-admin/admins', label: 'Admins' },
      { to: '/super-admin/sellers', label: 'Sellers' },
      { to: '/super-admin/products', label: 'Products' },
      { to: '/super-admin/product-management', label: 'Product management' },
      { to: '/super-admin/categories', label: 'Categories' },
      { to: '/super-admin/inventory', label: 'Inventory' },
      { to: '/super-admin/pricing', label: 'Pricing & coupons' },
      { to: '/super-admin/customers', label: 'Customers' },
      { to: '/super-admin/orders', label: 'Orders' },
      { to: '/super-admin/shipments', label: 'Shipments' },
      { to: '/super-admin/returns', label: 'Returns' },
      { to: '/super-admin/refunds', label: 'Refunds' },
      { to: '/super-admin/finance', label: 'Seller finance' },
      { to: '/super-admin/reports', label: 'Reports' },
      { to: '/super-admin/analytics', label: 'Analytics' },
      { to: '/super-admin/support', label: 'Support queue' },
      { to: '/super-admin/loyalty', label: 'Loyalty' },
      { to: '/super-admin/content', label: 'Storefront content' },
      { to: '/super-admin/tax', label: 'Tax rates' },
      { to: '/super-admin/consents', label: 'Consent documents' },
      { to: '/super-admin/system-audit', label: 'Audit trail' },
      { to: '/super-admin/config', label: 'Platform config' },
      { to: '/super-admin/reviews', label: 'Reviews' },
      { to: '/super-admin/notifications', label: 'Notification centre' },
      { to: '/super-admin/users', label: 'Users' },
      { to: '/super-admin/roles', label: 'Roles' },
      { to: '/super-admin/permissions', label: 'Permissions' },
      { to: '/super-admin/policies', label: 'Access policies' },
      { to: '/super-admin/user-roles', label: 'User roles' },
      { to: '/super-admin/assignments', label: 'Role assignments' },
      { to: '/super-admin/audit', label: 'Permission audit' },
      ...common]
    case 'ADMIN': return [{ to: '/admin', label: 'Dashboard', end: true }, { to: '/admin/users', label: 'Users', anyOf: ['MANAGE_USERS'] }, { to: '/admin/sellers', label: 'Sellers', anyOf: ['APPROVE_SELLER_KYC'] }, { to: '/admin/products', label: 'Products', anyOf: ['MODERATE_PRODUCTS'] }, { to: '/admin/product-management', label: 'Product management', anyOf: ['PRODUCT_VIEW'] }, { to: '/admin/categories', label: 'Categories', anyOf: ['MANAGE_CATEGORIES'] }, { to: '/admin/inventory', label: 'Inventory' }, { to: '/admin/pricing', label: 'Pricing & coupons', anyOf: ['MANAGE_COUPONS'] }, { to: '/admin/customers', label: 'Customers' }, { to: '/admin/orders', label: 'Orders', anyOf: ['VIEW_ORDERS'] }, { to: '/admin/shipments', label: 'Shipments', anyOf: ['VIEW_ORDERS'] }, { to: '/admin/returns', label: 'Returns', anyOf: ['MANAGE_RETURNS'] }, { to: '/admin/refunds', label: 'Refunds', anyOf: ['MANAGE_REFUNDS'] }, { to: '/admin/finance', label: 'Seller finance' }, { to: '/admin/reports', label: 'Reports', anyOf: ['VIEW_REPORTS'] }, { to: '/admin/analytics', label: 'Analytics', anyOf: ['VIEW_REPORTS'] }, { to: '/admin/support', label: 'Support queue', anyOf: ['MANAGE_RETURNS'] }, { to: '/admin/loyalty', label: 'Loyalty' }, { to: '/admin/content', label: 'Storefront content', anyOf: ['MODERATE_PRODUCTS'] }, { to: '/admin/tax', label: 'Tax rates', anyOf: ['MANAGE_PLATFORM_CONFIG'] }, { to: '/admin/consents', label: 'Consent documents', anyOf: ['MANAGE_PLATFORM_CONFIG'] }, { to: '/admin/audit', label: 'Audit trail', anyOf: ['VIEW_AUDIT_LOGS'] }, { to: '/admin/config', label: 'Platform config', anyOf: ['MANAGE_PLATFORM_CONFIG'] }, { to: '/admin/reviews', label: 'Reviews', anyOf: ['MODERATE_PRODUCTS'] }, { to: '/admin/notifications', label: 'Notification centre' }, ...common]
    case 'SELLER': return [{ to: '/seller', label: 'Dashboard', end: true }, { to: '/seller/kyc', label: 'Profile & KYC' }, { to: '/seller/products', label: 'Products' }, { to: '/seller/inventory', label: 'Inventory' }, { to: '/seller/orders', label: 'Orders' }, { to: '/seller/shipments', label: 'Shipments' }, { to: '/seller/returns', label: 'Returns' }, { to: '/seller/earnings', label: 'Earnings' }, { to: '/seller/pricing', label: 'Price history' }, { to: '/seller/analytics', label: 'Sales analytics' }, { to: '/seller/support', label: 'Help and support' }, ...common]
    case 'CUSTOMER': return [{ to: '/customer', label: 'Dashboard', end: true }, { to: '/shop', label: 'Shop' }, { to: '/cart', label: 'Cart' }, { to: '/orders', label: 'My orders' }, { to: '/returns', label: 'Returns & refunds' }, { to: '/customer/profile', label: 'My profile' }, { to: '/customer/addresses', label: 'Addresses' }, { to: '/customer/wishlist', label: 'Wishlist' }, { to: '/customer/loyalty', label: 'Rewards' }, { to: '/customer/support', label: 'Help and support' }, { to: '/customer/consents', label: 'Privacy and consents' }, ...common]
  }
}
/** Permissions required for a path, taken from the menu entry that owns it (undefined = no permission needed). */
export const requiredFor = (t: UserType, path: string): string[] | undefined =>
  navFor(t).find((i) => i.anyOf && (path === i.to || path.startsWith(`${i.to}/`)))?.anyOf
