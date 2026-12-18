import type { ReactElement } from 'react'
import { createBrowserRouter, Navigate } from 'react-router-dom'
import ProtectedRoute from './ProtectedRoute'
import PortalLayout from '../layouts/PortalLayout'
import LoginPage from '../features/auth/LoginPage'
import RegisterPage from '../features/auth/RegisterPage'
import VerifyOtpPage from '../features/auth/VerifyOtpPage'
import ForgotPasswordPage from '../features/auth/ForgotPasswordPage'
import ResetPasswordPage from '../features/auth/ResetPasswordPage'
import DashboardPage from '../features/auth/DashboardPage'
import SecurityPage from '../features/auth/SecurityPage'
import { NotFoundPage, UnauthorizedPage } from '../features/auth/SimplePages'
import RolesPage from '../features/super-admin/RolesPage'
import PermissionsPage from '../features/super-admin/PermissionsPage'
import PoliciesPage from '../features/super-admin/PoliciesPage'
import AssignmentsPage from '../features/super-admin/AssignmentsPage'
import AuditPage from '../features/super-admin/AuditPage'
import UsersPage from '../features/admin/UsersPage'
import AdminsPage from '../features/super-admin/AdminsPage'
import AdminDetailPage from '../features/super-admin/AdminDetailPage'
import AcceptInvitePage from '../features/auth/AcceptInvitePage'
import KycPage from '../features/seller/KycPage'
import ProductsPage from '../features/seller/ProductsPage'
import ProductEditPage from '../features/seller/ProductEditPage'
import { StoreHome, ShopPage, ProductPage } from '../features/store/StorePages'
import { ProductQueuePage, ProductReviewPage } from '../features/admin/ProductModerationPages'
import CategoriesPage from '../features/admin/CategoriesPage'
import { SellerInventoryPage, AdminInventoryPage } from '../features/inventory/InventoryPages'
import { PricingAdminPage, SellerPricingPage } from '../features/pricing/PricingPages'
import { CustomerProfilePage, AddressesPage, WishlistPage } from '../features/customer/CustomerPages'
import { CustomersPage, CustomerDetailPage } from '../features/admin/CustomersPages'
import { CartPage, CheckoutPage, GuestCartPage } from '../features/store/CartPages'
import { PaymentPage, OrdersPage, OrderPage } from '../features/store/OrderPages'
import { SellerOrdersPage, AdminOrdersPage, AdminOrderPage } from '../features/orders/SellerAdminOrders'
import { TrackPage, SellerShipmentsPage, AdminShipmentsPage, AdminShipmentPage } from '../features/orders/ShippingPages'
import { FinanceAdminPage, SellerEarningsPage } from '../features/finance/FinancePages'
import { NotificationsPage, NotificationAdminPage } from '../features/notifications/NotificationPages'
import { ReviewModerationPage } from '../features/store/Reviews'
import { ConfigPage, AuditPage as SystemAuditPage, ReportsPage } from '../features/platform/PlatformPages'
import { LoyaltyPage, LoyaltyAdminPage } from '../features/loyalty/LoyaltyPages'
import { MySupportPage, MyTicketPage, SupportAdminPage, SupportAdminTicketPage } from '../features/support/SupportPages'
import { ContentAdminPage, PublicContentPage } from '../features/content/ContentPages'
import { AnalyticsAdminPage, SellerAnalyticsPage } from '../features/analytics/AnalyticsPages'
import { ConsentsPage, ConsentAdminPage } from '../features/consents/ConsentPages'
import { TaxAdminPage } from '../features/tax/TaxPages'
import { MyReturnsPage, MyReturnPage, ReturnsQueuePage, ReturnWorkPage, RefundsPage } from '../features/orders/ReturnPages'
import SellersPage from '../features/admin/SellersPage'
import SellerReviewPage from '../features/admin/SellerReviewPage'
import type { UserType } from '../types/auth'
import UserRolesPage from '../features/super-admin/UserRolesPage'
import StaffProductsPage from '../features/admin/StaffProductsPage'

const portal = (path: string, allow: UserType[], extra: { path: string; element: ReactElement }[] = []) => ({
  element: <ProtectedRoute allow={allow} />,
  children: [{ element: <PortalLayout />, children: [{ path, element: <DashboardPage /> }, ...extra] }],
})

export const routes = [
  { path: '/', element: <StoreHome /> },
  { path: '/shop', element: <ShopPage /> },
  { path: '/track', element: <TrackPage /> },
  { path: '/shop/products/:id', element: <ProductPage /> },
  { path: '/login', element: <LoginPage /> },
  { path: '/guest-cart', element: <GuestCartPage /> },
  { path: '/pages/:slug', element: <PublicContentPage /> },
  { path: '/register', element: <RegisterPage /> },
  { path: '/verify-otp', element: <VerifyOtpPage /> },
  { path: '/forgot-password', element: <ForgotPasswordPage /> },
  { path: '/reset-password', element: <ResetPasswordPage /> },
  { path: '/accept-invite', element: <AcceptInvitePage /> },
  { path: '/unauthorized', element: <UnauthorizedPage /> },
  portal('/customer', ['CUSTOMER'], [{ path: '/customer/loyalty', element: <LoyaltyPage /> }, { path: '/customer/support', element: <MySupportPage scope="customer" /> }, { path: '/customer/support/:id', element: <MyTicketPage scope="customer" /> }, { path: '/customer/consents', element: <ConsentsPage /> }, { path: '/customer/profile', element: <CustomerProfilePage /> }, { path: '/customer/addresses', element: <AddressesPage /> }, { path: '/customer/wishlist', element: <WishlistPage /> }]),
  portal('/seller', ['SELLER'], [{ path: '/seller/support', element: <MySupportPage scope="seller" /> }, { path: '/seller/support/:id', element: <MyTicketPage scope="seller" /> }, { path: '/seller/analytics', element: <SellerAnalyticsPage /> }, { path: '/seller/kyc', element: <KycPage /> }, { path: '/seller/products', element: <ProductsPage /> }, { path: '/seller/inventory', element: <SellerInventoryPage /> }, { path: '/seller/pricing', element: <SellerPricingPage /> }, { path: '/seller/orders', element: <SellerOrdersPage /> }, { path: '/seller/shipments', element: <SellerShipmentsPage /> }, { path: '/seller/earnings', element: <SellerEarningsPage /> }, { path: '/seller/returns', element: <ReturnsQueuePage scope="seller" /> }, { path: '/seller/returns/:id', element: <ReturnWorkPage scope="seller" /> }, { path: '/seller/products/:id', element: <ProductEditPage /> }]),
  portal('/admin', ['ADMIN'], [{ path: '/admin/loyalty', element: <LoyaltyAdminPage /> }, { path: '/admin/support', element: <SupportAdminPage /> }, { path: '/admin/support/:id', element: <SupportAdminTicketPage /> }, { path: '/admin/content', element: <ContentAdminPage /> }, { path: '/admin/analytics', element: <AnalyticsAdminPage /> }, { path: '/admin/consents', element: <ConsentAdminPage /> }, { path: '/admin/tax', element: <TaxAdminPage /> }, { path: '/admin/users', element: <UsersPage /> }, { path: '/admin/sellers', element: <SellersPage /> }, { path: '/admin/products', element: <ProductQueuePage /> }, { path: '/admin/product-management', element: <StaffProductsPage /> }, { path: '/admin/products/:id', element: <ProductReviewPage /> }, { path: '/admin/categories', element: <CategoriesPage /> }, { path: '/admin/inventory', element: <AdminInventoryPage /> }, { path: '/admin/pricing', element: <PricingAdminPage /> }, { path: '/admin/customers', element: <CustomersPage /> }, { path: '/admin/orders', element: <AdminOrdersPage /> }, { path: '/admin/orders/:id', element: <AdminOrderPage /> }, { path: '/admin/shipments', element: <AdminShipmentsPage /> }, { path: '/admin/shipments/:id', element: <AdminShipmentPage /> }, { path: '/admin/returns', element: <ReturnsQueuePage scope="admin" /> }, { path: '/admin/returns/:id', element: <ReturnWorkPage scope="admin" /> }, { path: '/admin/refunds', element: <RefundsPage /> }, { path: '/admin/finance', element: <FinanceAdminPage /> }, { path: '/admin/reports', element: <ReportsPage /> }, { path: '/admin/audit', element: <SystemAuditPage /> }, { path: '/admin/config', element: <ConfigPage /> }, { path: '/admin/reviews', element: <ReviewModerationPage /> }, { path: '/admin/notifications', element: <NotificationAdminPage /> }, { path: '/admin/customers/:id', element: <CustomerDetailPage /> }, { path: '/admin/sellers/:id', element: <SellerReviewPage /> }]),
  portal('/super-admin', ['SUPER_ADMIN'], [
    { path: '/super-admin/sellers', element: <SellersPage /> },
    { path: '/super-admin/products', element: <ProductQueuePage /> },
    { path: '/super-admin/products/:id', element: <ProductReviewPage /> },
    { path: '/super-admin/categories', element: <CategoriesPage /> },
    { path: '/super-admin/inventory', element: <AdminInventoryPage /> },
    { path: '/super-admin/pricing', element: <PricingAdminPage /> },
    { path: '/super-admin/customers', element: <CustomersPage /> },
    { path: '/super-admin/orders', element: <AdminOrdersPage /> },
    { path: '/super-admin/orders/:id', element: <AdminOrderPage /> },
    { path: '/super-admin/shipments', element: <AdminShipmentsPage /> },
    { path: '/super-admin/shipments/:id', element: <AdminShipmentPage /> },
    { path: '/super-admin/returns', element: <ReturnsQueuePage scope="admin" /> },
    { path: '/super-admin/returns/:id', element: <ReturnWorkPage scope="admin" /> },
    { path: '/super-admin/refunds', element: <RefundsPage /> },
    { path: '/super-admin/finance', element: <FinanceAdminPage /> },
    { path: '/super-admin/reports', element: <ReportsPage /> },
    { path: '/super-admin/loyalty', element: <LoyaltyAdminPage /> },
    { path: '/super-admin/support', element: <SupportAdminPage /> },
    { path: '/super-admin/support/:id', element: <SupportAdminTicketPage /> },
    { path: '/super-admin/content', element: <ContentAdminPage /> },
    { path: '/super-admin/analytics', element: <AnalyticsAdminPage /> },
    { path: '/super-admin/consents', element: <ConsentAdminPage /> },
    { path: '/super-admin/tax', element: <TaxAdminPage /> },
    { path: '/super-admin/system-audit', element: <SystemAuditPage /> },
    { path: '/super-admin/config', element: <ConfigPage /> },
    { path: '/super-admin/reviews', element: <ReviewModerationPage /> },
    { path: '/super-admin/notifications', element: <NotificationAdminPage /> },
    { path: '/super-admin/customers/:id', element: <CustomerDetailPage /> },
    { path: '/super-admin/sellers/:id', element: <SellerReviewPage /> },
    { path: '/super-admin/admins', element: <AdminsPage /> },
    { path: '/super-admin/admins/:id', element: <AdminDetailPage /> },
    { path: '/super-admin/users', element: <UsersPage /> },
    { path: '/super-admin/roles', element: <RolesPage /> },
    { path: '/super-admin/permissions', element: <PermissionsPage /> },
    { path: '/super-admin/policies', element: <PoliciesPage /> },
    { path: '/super-admin/assignments', element: <AssignmentsPage /> },
    { path: '/super-admin/user-roles', element: <UserRolesPage /> },
    { path: '/super-admin/product-management', element: <StaffProductsPage /> },
    { path: '/super-admin/audit', element: <AuditPage /> },
  ]),
  {
    element: <ProtectedRoute allow={['CUSTOMER']} />,
    children: [{ path: '/cart', element: <CartPage /> }, { path: '/checkout', element: <CheckoutPage /> }, { path: '/checkout/:id', element: <PaymentPage /> }, { path: '/orders', element: <OrdersPage /> }, { path: '/orders/:id', element: <OrderPage /> }, { path: '/returns', element: <MyReturnsPage /> }, { path: '/returns/:id', element: <MyReturnPage /> }],
  },
  {
    element: <ProtectedRoute />,
    children: [{ element: <PortalLayout />, children: [{ path: '/account/security', element: <SecurityPage /> }, { path: '/notifications', element: <NotificationsPage /> }] }],
  },
  { path: '/dashboard', element: <Navigate to="/" replace /> },
  { path: '*', element: <NotFoundPage /> },
]

export const makeRouter = () => createBrowserRouter(routes)