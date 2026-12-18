import { useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import StoreLayout from '../../layouts/StoreLayout'
import SecureImage from '../../components/SecureImage'
import { Alert, Badge, Button, SelectField, Spinner, TextField } from '../../components/ui'
import { Pagination } from '../../components/Table'
import { catalogApi, inr, publicImagePath } from '../../services/catalogApi'
import { availability } from '../../services/inventoryApi'
import { pricingApi } from '../../services/pricingApi'
import { customerApi } from '../../services/customerApi'
import { cartApi } from '../../services/cartApi'
import { Banners } from '../content/ContentPages'
import { guestCart } from '../../services/guestApi'
import { useToast } from '../../components/feedback'
import { ReviewsSection, Stars } from './Reviews'
import { ProductDeliveryCheck } from '../delivery/DeliveryEstimate'
import { useAppSelector } from '../../store'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { toApiError } from '../../services/apiClient'
import type { ProductCard } from '../../types/catalog'

function Card({ p }: { p: ProductCard }) {
  return (
    <Link to={`/shop/products/${p.id}`} className="group overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm transition hover:shadow-md" aria-label={p.title}>
      <SecureImage isPublic path={p.primaryImageId ? publicImagePath(p.id, p.primaryImageId) : null} alt={p.title} className="aspect-square w-full" />
      <div className="space-y-1 p-3">
        {p.brand && <div className="text-xs uppercase tracking-wide text-slate-400">{p.brand}</div>}
        <div className="line-clamp-2 text-sm font-medium text-slate-900 group-hover:text-indigo-600">{p.title}</div>
        <div className="text-base font-bold text-slate-900">{p.minPrice != null ? <>from {inr(p.minPrice)}</> : <span className="text-sm font-normal text-slate-400">Price on request</span>}</div>
      </div>
    </Link>
  )
}

export function StoreHome() {
  const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const latest = useQuery({ queryKey: ['browse', 'home'], queryFn: () => catalogApi.browse({ page: 0, size: 8 }) })
  const offers = useQuery({ queryKey: ['live-offers'], queryFn: pricingApi.liveOffers })
  const roots = (cats.data ?? []).filter((c) => !c.parentId)
  return (
    <StoreLayout>
      <Banners placement="HOME_HERO" /><Banners placement="HOME_STRIP" />
      {offers.data && offers.data.length > 0 && <div role="status" className="mb-4 flex flex-wrap gap-2 rounded-xl bg-amber-50 p-3 text-sm text-amber-900">{offers.data.map((o) => <span key={o.id} className="rounded-full bg-amber-100 px-3 py-1 font-medium">{o.name}</span>)}</div>}
      <section className="rounded-2xl bg-gradient-to-r from-indigo-600 to-violet-600 p-8 text-white">
        <h1 className="text-3xl font-bold">Everything you need, from sellers you can trust</h1>
        <p className="mt-2 max-w-xl text-indigo-100">Browse products from verified sellers. Every listing is reviewed by our moderators before it goes live.</p>
        <Link to="/shop" className="mt-4 inline-block rounded-lg bg-white px-5 py-2.5 font-semibold text-indigo-700">Shop now</Link>
      </section>
      {roots.length > 0 && (
        <section className="mt-8"><h2 className="mb-3 text-lg font-semibold text-slate-900">Shop by category</h2>
          <div className="grid gap-3 sm:grid-cols-3 lg:grid-cols-5">{roots.map((c) => <Link key={c.id} to={`/shop?categoryId=${c.id}`} className="rounded-xl border border-slate-200 bg-white p-4 text-center font-medium text-slate-700 hover:border-indigo-400 hover:text-indigo-600">{c.name}</Link>)}</div></section>)}
      <section className="mt-8"><h2 className="mb-3 text-lg font-semibold text-slate-900">New arrivals</h2>
        {latest.isLoading ? <Spinner /> : latest.error ? <Alert>{toApiError(latest.error).message}</Alert> : <div className="grid grid-cols-2 gap-4 md:grid-cols-4">{latest.data?.items.map((p) => <Card key={p.id} p={p} />)}</div>}
      </section>
    </StoreLayout>
  )
}

export function ShopPage() {
  const [sp, setSp] = useSearchParams()
  const q = sp.get('q') ?? ''; const categoryId = sp.get('categoryId') ?? ''; const brand = sp.get('brand') ?? ''; const sort = sp.get('sort') ?? 'newest'
  const min = sp.get('minPrice') ?? ''; const max = sp.get('maxPrice') ?? ''; const page = Number(sp.get('page') ?? 0)
  const [lo, setLo] = useState(min); const [hi, setHi] = useState(max)
  const cats = useQuery({ queryKey: ['categories'], queryFn: catalogApi.categories })
  const brands = useQuery({ queryKey: ['brands'], queryFn: catalogApi.brands })
  const list = useQuery({
    queryKey: ['browse', q, categoryId, brand, sort, min, max, page],
    queryFn: () => catalogApi.browse({ q: q || undefined, categoryId: categoryId || undefined, brand: brand || undefined, sort, minPrice: min ? Number(min) : undefined, maxPrice: max ? Number(max) : undefined, page, size: 12 }),
    placeholderData: (p) => p,
  })
  const set = (k: string, v: string) => { const n = new URLSearchParams(sp); if (v) n.set(k, v); else n.delete(k); if (k !== 'page') n.delete('page'); setSp(n) }
  const roots = (cats.data ?? []).filter((c) => !c.parentId)
  return (
    <StoreLayout>
      <div className="grid gap-6 md:grid-cols-[14rem_1fr]">
        <aside aria-label="Filters" className="space-y-4">
          <div><h2 className="mb-2 text-sm font-semibold text-slate-900">Categories</h2>
            <ul className="space-y-1 text-sm">
              <li><button className={`hover:text-indigo-600 ${!categoryId ? 'font-semibold text-indigo-600' : 'text-slate-600'}`} onClick={() => set('categoryId', '')}>All</button></li>
              {roots.map((r) => (<li key={r.id}><button className={`hover:text-indigo-600 ${categoryId === r.id ? 'font-semibold text-indigo-600' : 'text-slate-600'}`} onClick={() => set('categoryId', r.id)}>{r.name}</button>
                <ul className="ml-3">{(cats.data ?? []).filter((c) => c.parentId === r.id).map((c) => <li key={c.id}><button className={`hover:text-indigo-600 ${categoryId === c.id ? 'font-semibold text-indigo-600' : 'text-slate-500'}`} onClick={() => set('categoryId', c.id)}>{c.name}</button></li>)}</ul></li>))}
            </ul></div>
          <SelectField label="Brand" value={brand} onChange={(e) => set('brand', e.target.value)}><option value="">All brands</option>{brands.data?.map((b) => <option key={b}>{b}</option>)}</SelectField>
          <form className="space-y-2" onSubmit={(e) => { e.preventDefault(); const n = new URLSearchParams(sp); lo ? n.set('minPrice', lo) : n.delete('minPrice'); hi ? n.set('maxPrice', hi) : n.delete('maxPrice'); n.delete('page'); setSp(n) }}>
            <TextField label="Min price" inputMode="numeric" value={lo} onChange={(e) => setLo(e.target.value.replace(/[^0-9]/g, ''))} />
            <TextField label="Max price" inputMode="numeric" value={hi} onChange={(e) => setHi(e.target.value.replace(/[^0-9]/g, ''))} />
            <Button type="submit" variant="secondary" className="w-full">Apply price</Button>
          </form>
        </aside>
        <section>
          <div className="mb-4 flex flex-wrap items-end justify-between gap-3">
            <h1 className="text-xl font-bold text-slate-900">{q ? `Results for “${q}”` : 'All products'} {list.data && <span className="text-sm font-normal text-slate-500">({list.data.total})</span>}</h1>
            <div className="w-48"><SelectField label="Sort by" value={sort} onChange={(e) => set('sort', e.target.value)}><option value="newest">Newest</option><option value="price_asc">Price: low to high</option><option value="price_desc">Price: high to low</option><option value="rating">Top rated</option></SelectField></div>
          </div>
          {list.isLoading ? <Spinner /> : list.error ? <Alert>{toApiError(list.error).message}</Alert> : list.data && list.data.items.length === 0 ? <p className="rounded-xl border border-dashed border-slate-300 bg-white p-8 text-center text-slate-500">No products match your filters.</p> : (
            <div className="grid grid-cols-2 gap-4 lg:grid-cols-3">{list.data?.items.map((p) => <Card key={p.id} p={p} />)}</div>)}
          {list.data && <Pagination page={page} size={12} total={list.data.total} onPage={(p) => set('page', String(p))} />}
        </section>
      </div>
    </StoreLayout>
  )
}

export function ProductPage() {
  const { id = '' } = useParams(); const nav = useNavigate()
  const q = useQuery({ queryKey: ['product', id], queryFn: () => catalogApi.detail(id), retry: false })
  const [img, setImg] = useState<string | null>(null); const [variant, setVariant] = useState<string | null>(null)
  const skuList = (q.data?.variants ?? []).map((v) => v.variant.sku)
  const stock = useQuery({ queryKey: ['availability', skuList.join(',')], queryFn: () => availability(skuList), enabled: skuList.length > 0 })
  const toast = useToast(); const me = useAppSelector((s) => s.auth.user); const qc = useQueryClient(); const isCustomer = me?.userType === 'CUSTOMER'
  const wl = useQuery({ queryKey: ['wishlist-ids'], queryFn: customerApi.wishlistIds, enabled: isCustomer })
  const toggleWish = useMutation({ mutationFn: (saved: boolean) => (saved ? customerApi.removeWish(id) : customerApi.addWish(id)), onSuccess: () => { qc.invalidateQueries({ queryKey: ['wishlist-ids'] }); qc.invalidateQueries({ queryKey: ['wishlist'] }) } })
  const addAsGuest = useMutation({ mutationFn: (sku: string) => guestCart.add(sku, 1), onSuccess: (c) => { qc.setQueryData(['guest-cart'], c); toast('success', 'Added to your cart'); nav('/guest-cart') }, onError: (e) => toast('error', toApiError(e).message) })
  const addToCart = useMutation({ mutationFn: (sku: string) => cartApi.add(sku, 1), onSuccess: (c) => { qc.setQueryData(['cart'], c); toast('success', 'Added to your cart') }, onError: (e) => toast('error', toApiError(e).message) })
  if (q.isLoading) return <StoreLayout><Spinner /></StoreLayout>
  if (q.error || !q.data) return <StoreLayout><Alert>This product is not available.</Alert><Button variant="secondary" className="mt-3" onClick={() => nav('/shop')}>Back to shop</Button></StoreLayout>
  const { product: p, category, variants, images } = q.data
  const active = variants.filter((v) => v.variant.status === 'ACTIVE')
  const selected = active.find((v) => v.variant.id === variant) ?? active[0]
  const shown = img ?? images.find((i) => i.primary)?.id ?? images[0]?.id
  return (
    <StoreLayout>
      <nav aria-label="Breadcrumb" className="mb-3 text-sm text-slate-500"><Link to="/shop" className="hover:text-indigo-600">Shop</Link>{category && <> / <Link to={`/shop?categoryId=${category.id}`} className="hover:text-indigo-600">{category.name}</Link></>}</nav>
      <div className="grid gap-8 md:grid-cols-2">
        <div>
          <SecureImage isPublic path={shown ? publicImagePath(p.id, shown) : null} alt={p.title} className="aspect-square w-full rounded-xl border border-slate-200" />
          {images.length > 1 && <div className="mt-3 flex gap-2">{images.map((i) => <button key={i.id} aria-label="Show image" onClick={() => setImg(i.id)} className={`h-16 w-16 overflow-hidden rounded-lg border-2 ${shown === i.id ? 'border-indigo-600' : 'border-transparent'}`}><SecureImage isPublic path={publicImagePath(p.id, i.id)} alt="" className="h-16 w-16" /></button>)}</div>}
        </div>
        <div className="space-y-4">
          {p.brand && <div className="text-sm uppercase tracking-wide text-slate-400">{p.brand}</div>}
          <h1 className="text-2xl font-bold text-slate-900">{p.title}</h1>
          {p.ratingCount > 0 && <div className="flex items-center gap-2 text-sm"><Stars n={p.ratingAvg} /><span className="text-slate-500">{p.ratingAvg} ({p.ratingCount})</span></div>}
          <div className="text-3xl font-bold text-slate-900" data-testid="price">{inr(selected?.offer?.price ?? p.minPrice)}</div>
          {active.length > 0 && (
            <fieldset><legend className="mb-2 text-sm font-medium text-slate-700">Choose a variant</legend>
              <div className="flex flex-wrap gap-2">{active.map((v) => (
                <label key={v.variant.id} className={`cursor-pointer rounded-lg border px-3 py-2 text-sm ${selected?.variant.id === v.variant.id ? 'border-indigo-600 bg-indigo-50' : 'border-slate-300 bg-white'}`}>
                  <input type="radio" name="variant" className="sr-only" checked={selected?.variant.id === v.variant.id} onChange={() => setVariant(v.variant.id)} />
                  {Object.values(v.variant.attributes).join(' / ') || v.variant.sku} <span className="text-xs text-slate-500">{inr(v.offer?.price)}</span>
                </label>))}</div></fieldset>)}
          {selected && <p className="text-xs text-slate-500">SKU {selected.variant.sku}</p>}
          {selected && stock.data && (stock.data[selected.variant.sku]?.inStock ? <Badge tone="green">{stock.data[selected.variant.sku].available < 10 ? `Only ${stock.data[selected.variant.sku].available} left` : 'In stock'}</Badge> : <Badge tone="red">Out of stock</Badge>)}
          <p className="whitespace-pre-line text-slate-700">{p.description}</p>
          {p.specifications.length > 0 && <div><h2 className="mb-1 font-semibold text-slate-900">Specifications</h2>
            <dl className="divide-y rounded-lg border border-slate-200 bg-white text-sm">{p.specifications.map((s) => <div key={s.name} className="flex justify-between px-3 py-2"><dt className="text-slate-500">{s.name}</dt><dd>{s.value}</dd></div>)}</dl></div>}
          {Object.keys(p.attributes).length > 0 && <div className="flex flex-wrap gap-2">{Object.entries(p.attributes).map(([k, v]) => <Badge key={k} tone="indigo">{k}: {v}</Badge>)}</div>}
          {isCustomer && <Button variant="secondary" aria-pressed={wl.data?.includes(id)} loading={toggleWish.isPending} onClick={() => toggleWish.mutate(!!wl.data?.includes(id))}>{wl.data?.includes(id) ? '♥ Saved to wishlist' : '♡ Save to wishlist'}</Button>}
          {!me && <p className="text-sm text-slate-500"><Link to="/login" className="text-indigo-600 hover:underline">Sign in</Link> to save products and order.</p>}
          {selected && (me?.userType === 'CUSTOMER' || !me) && <ProductDeliveryCheck productId={p.id} sku={selected.variant.sku} />}
          {selected && (me?.userType === 'CUSTOMER' || !me) && (
            <div className="flex flex-wrap gap-2">
              <Button disabled={stock.data ? !stock.data[selected.variant.sku]?.inStock : false} loading={addToCart.isPending || addAsGuest.isPending} onClick={() => { if (!me) addAsGuest.mutate(selected.variant.sku); else addToCart.mutate(selected.variant.sku) }}>Add to cart</Button>
              {me?.userType === 'CUSTOMER' && <Link to="/cart" className="rounded-lg border border-slate-300 px-4 py-2.5 text-sm font-semibold text-slate-700">Go to cart</Link>}
            </div>)}
        </div>
      </div>
      <ReviewsSection productId={p.id} />
    </StoreLayout>
  )
}
