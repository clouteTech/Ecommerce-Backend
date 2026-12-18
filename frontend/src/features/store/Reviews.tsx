import { useState } from 'react'
import { Link } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import { Alert, Badge, Button, Card, SelectField, Spinner, TextField } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'
import { DataTable, Pagination } from '../../components/Table'
import { useAppSelector } from '../../store'
import { HelpfulVotes, ModerationPhotos, MyReviewPhotos, ReviewPhotos } from './ReviewExtras'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
interface Paged<T> { items: T[]; page: number; size: number; total: number; totalPages: number }
interface PublicReview { id: string; rating: number; comment: string; createdAt: string; helpfulCount: number; notHelpfulCount: number; imageIds: string[] }
interface Summary { average: number; count: number; distribution: Record<string, number> }
interface AdminReview { review: { id: string; productId: string; rating: number; comment: string; status: string; createdAt: string; reportCount: number; reportReasons: string[]; moderationNote?: string | null }; productTitle: string }

const reviewApi = {
  list: (id: string, page: number, sort: string) => d(api.get<Paged<PublicReview>>(`/api/catalog/products/${id}/reviews`, { params: { page, size: 5, sort } })),
  mine: (productId: string) => d(api.get<{ id: string } | null>('/api/customer/reviews/mine', { params: { productId } })),
  summary: (id: string) => d(api.get<Summary>(`/api/catalog/products/${id}/rating`)),
  eligibility: (productId: string) => d(api.get<{ verified: boolean; alreadyReviewed: boolean }>('/api/customer/reviews/eligibility', { params: { productId } })),
  write: (b: { productId: string; rating: number; comment: string }) => d(api.post('/api/customer/reviews', b)),
  report: (id: string, reason: string) => api.post(`/api/customer/reviews/${id}/report`, { reason }),
  adminList: (params: { status: string; reported: boolean; page: number }) => d(api.get<Paged<AdminReview>>('/api/admin/reviews', { params: { status: params.status, reported: params.reported, page: params.page, size: 10 } })),
  adminStats: () => d(api.get<Record<string, number>>('/api/admin/reviews/stats')),
  decide: (id: string, b: { approve: boolean; note?: string }) => d(api.post(`/api/admin/reviews/${id}/decision`, b)),
}

export const Stars = ({ n }: { n: number }) => <span aria-label={`${n} out of 5 stars`} className="text-amber-500">{'★'.repeat(Math.round(n))}<span className="text-slate-300">{'★'.repeat(5 - Math.round(n))}</span></span>

function WriteReview({ productId, onClose }: { productId: string; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const [rating, setRating] = useState(5); const [comment, setComment] = useState('')
  const m = useMutation({ mutationFn: () => reviewApi.write({ productId, rating, comment }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['review-elig', productId] }); toast('success', 'Thanks! Your review will appear once a moderator approves it.'); onClose() } })
  return (
    <Modal title="Write a review" onClose={onClose}>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); m.mutate() }}>
        {m.error && <Alert>{toApiError(m.error).message}</Alert>}
        <SelectField label="Rating" value={String(rating)} onChange={(e) => setRating(Number(e.target.value))}>{[5, 4, 3, 2, 1].map((n) => <option key={n} value={n}>{n} - {['', 'Poor', 'Fair', 'Good', 'Very good', 'Excellent'][n]}</option>)}</SelectField>
        <div><label htmlFor="rv" className="mb-1 block text-sm font-medium text-slate-700">Your review (optional)</label><textarea id="rv" rows={4} maxLength={1000} value={comment} onChange={(e) => setComment(e.target.value)} className="w-full rounded-lg border border-slate-300 px-3 py-2 text-sm" /></div>
        <div className="flex justify-end gap-2"><Button variant="secondary" type="button" onClick={onClose}>Cancel</Button><Button type="submit" loading={m.isPending}>Submit review</Button></div>
      </form>
    </Modal>
  )
}

export function ReviewsSection({ productId }: { productId: string }) {
  const me = useAppSelector((s) => s.auth.user); const toast = useToast(); const [page, setPage] = useState(0); const [writing, setWriting] = useState(false); const [reporting, setReporting] = useState<string | null>(null); const [sort, setSort] = useState('recent'); const [photos, setPhotos] = useState(false); const [reason, setReason] = useState('')
  const sum = useQuery({ queryKey: ['rating', productId], queryFn: () => reviewApi.summary(productId) })
  const list = useQuery({ queryKey: ['reviews', productId, page, sort], queryFn: () => reviewApi.list(productId, page, sort), placeholderData: (p) => p })
  const el = useQuery({ queryKey: ['review-elig', productId], queryFn: () => reviewApi.eligibility(productId), enabled: me?.userType === 'CUSTOMER' })
  const mine = useQuery({ queryKey: ['my-review', productId], queryFn: () => reviewApi.mine(productId), enabled: me?.userType === 'CUSTOMER' && !!el.data?.alreadyReviewed })
  const rep = useMutation({ mutationFn: () => reviewApi.report(reporting!, reason.trim()), onSuccess: () => { toast('success', 'Thanks, a moderator will look at it'); setReporting(null); setReason('') }, onError: (e) => toast('error', toApiError(e).message) })
  return (
    <section className="mt-10" aria-label="Customer reviews">
      <h2 className="mb-3 text-xl font-bold text-slate-900">Customer reviews</h2>
      <div className="grid gap-6 md:grid-cols-[14rem_1fr]">
        <div>{sum.data && <><div className="text-4xl font-bold">{sum.data.average || '-'}<span className="text-base font-normal text-slate-500"> / 5</span></div><Stars n={sum.data.average} /><p className="text-sm text-slate-500">{sum.data.count} review{sum.data.count === 1 ? '' : 's'}</p>
          <ul className="mt-2 space-y-1 text-xs">{Object.entries(sum.data.distribution).map(([k, v]) => <li key={k} className="flex items-center gap-2"><span className="w-4">{k}★</span><span className="h-2 flex-1 rounded bg-slate-200"><span className="block h-2 rounded bg-amber-400" style={{ width: `${sum.data!.count ? (v / sum.data!.count) * 100 : 0}%` }} /></span><span className="w-4 text-right">{v}</span></li>)}</ul></>}
          <div className="mt-4">{me?.userType === 'CUSTOMER' ? (el.data?.alreadyReviewed ? <div className="space-y-2"><p className="text-sm text-slate-500">You reviewed this product.</p>{mine.data && <Button variant="secondary" onClick={() => setPhotos(true)}>Add or remove photos</Button>}</div> : el.data?.verified ? <Button onClick={() => setWriting(true)}>Write a review</Button> : <p className="text-xs text-slate-500">Only customers who received this product can review it.</p>) : !me ? <p className="text-xs text-slate-500"><Link to="/login" className="text-indigo-600 hover:underline">Sign in</Link> to review products you bought.</p> : null}</div></div>
        <div><div className="mb-3 w-52"><SelectField label="Sort reviews" value={sort} onChange={(e) => { setSort(e.target.value); setPage(0) }}><option value="recent">Most recent</option><option value="helpful">Most helpful</option><option value="rating_high">Highest rating</option><option value="rating_low">Lowest rating</option></SelectField></div>{list.isLoading ? <Spinner /> : list.data?.items.length === 0 ? <p className="text-sm text-slate-500">No reviews yet.</p> : (
          <ul className="space-y-4">{list.data?.items.map((r) => <li key={r.id} className="border-b border-slate-200 pb-3"><div className="flex items-center gap-2"><Stars n={r.rating} /><Badge tone="green">Verified purchase</Badge><span className="text-xs text-slate-400">{new Date(r.createdAt).toLocaleDateString()}</span></div>{r.comment && <p className="mt-1 text-sm text-slate-700">{r.comment}</p>}
            <ReviewPhotos reviewId={r.id} imageIds={r.imageIds ?? []} /><HelpfulVotes reviewId={r.id} productId={productId} helpful={r.helpfulCount ?? 0} notHelpful={r.notHelpfulCount ?? 0} canVote={me?.userType === 'CUSTOMER' && mine.data?.id !== r.id} />
            {me?.userType === 'CUSTOMER' && <button className="mt-1 text-xs text-slate-500 hover:text-red-600 hover:underline" aria-label={`Report review ${r.id}`} onClick={() => setReporting(r.id)}>Report</button>}</li>)}</ul>)}
          {list.data && <Pagination page={page} size={5} total={list.data.total} onPage={setPage} />}</div>
      </div>
      {photos && mine.data && <MyReviewPhotos reviewId={mine.data.id} onClose={() => setPhotos(false)} />}
      {writing && <WriteReview productId={productId} onClose={() => setWriting(false)} />}
      {reporting && <Modal title="Report review" onClose={() => setReporting(null)}><div className="space-y-4"><TextField label="What is wrong with this review?" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={200} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setReporting(null)}>Cancel</Button><Button variant="danger" disabled={reason.trim().length < 3} loading={rep.isPending} onClick={() => rep.mutate()}>Report</Button></div></div></Modal>}
    </section>
  )
}

export function ReviewModerationPage() {
  const qc = useQueryClient(); const toast = useToast(); const [status, setStatus] = useState('PENDING'); const [reported, setReported] = useState(false); const [page, setPage] = useState(0); const [target, setTarget] = useState<{ id: string; approve: boolean } | null>(null); const [note, setNote] = useState('')
  const stats = useQuery({ queryKey: ['review-stats'], queryFn: reviewApi.adminStats })
  const list = useQuery({ queryKey: ['admin-reviews', status, reported, page], queryFn: () => reviewApi.adminList({ status, reported, page }), placeholderData: (p) => p })
  const m = useMutation({ mutationFn: () => reviewApi.decide(target!.id, { approve: target!.approve, note: note.trim() || undefined }), onSuccess: () => { qc.invalidateQueries({ queryKey: ['admin-reviews'] }); qc.invalidateQueries({ queryKey: ['review-stats'] }); toast('success', target!.approve ? 'Review approved' : 'Review rejected'); setTarget(null); setNote('') } })
  return (
    <div className="space-y-4"><div><h1 className="text-2xl font-bold text-slate-900">Review moderation</h1><p className="text-sm text-slate-500">Approve reviews before they appear and handle reported ones.</p></div>
      <div className="grid gap-3 sm:grid-cols-3">{['pending', 'approved', 'rejected'].map((k) => <Card key={k}><p className="text-3xl font-bold">{stats.data?.[k] ?? '-'}</p><p className="text-xs capitalize text-slate-500">{k}</p></Card>)}</div>
      <Card><div className="mb-3 grid gap-3 sm:grid-cols-2"><SelectField label="Status" value={status} disabled={reported} onChange={(e) => { setStatus(e.target.value); setPage(0) }}><option>PENDING</option><option>APPROVED</option><option>REJECTED</option></SelectField>
        <label className="flex items-center gap-2 self-end pb-2 text-sm"><input type="checkbox" checked={reported} onChange={(e) => { setReported(e.target.checked); setPage(0) }} />Show reported reviews</label></div>
        {list.error && <Alert>{toApiError(list.error).message}</Alert>}
        <DataTable loading={list.isLoading} rows={list.data?.items} rowKey={(r) => r.review.id} empty="Nothing to moderate." columns={[{ header: 'Product', cell: (r) => r.productTitle }, { header: 'Rating', cell: (r) => <Stars n={r.review.rating} /> }, { header: 'Photos', cell: (r) => <ModerationPhotos reviewId={r.review.id} /> }, { header: 'Review', cell: (r) => <span className="text-sm">{r.review.comment || <i className="text-slate-400">no text</i>}{r.review.reportCount > 0 && <span className="ml-2"><Badge tone="red">{r.review.reportCount} report(s)</Badge> <span className="text-xs text-slate-500">{r.review.reportReasons.join('; ')}</span></span>}</span> }, { header: 'Status', cell: (r) => <Badge tone={r.review.status === 'APPROVED' ? 'green' : r.review.status === 'REJECTED' ? 'red' : 'amber'}>{r.review.status}</Badge> },
          { header: '', cell: (r) => <div className="flex gap-1">{r.review.status !== 'APPROVED' && <Button variant="secondary" aria-label={`Approve review ${r.review.id}`} onClick={() => setTarget({ id: r.review.id, approve: true })}>Approve</Button>}{r.review.status !== 'REJECTED' && <Button variant="danger" aria-label={`Reject review ${r.review.id}`} onClick={() => setTarget({ id: r.review.id, approve: false })}>Reject</Button>}</div> }]} />
        {list.data && <Pagination page={page} size={10} total={list.data.total} onPage={setPage} />}</Card>
      {target && <Modal title={target.approve ? 'Approve review' : 'Reject review'} onClose={() => setTarget(null)}><div className="space-y-4">{m.error && <Alert>{toApiError(m.error).message}</Alert>}<TextField label={target.approve ? 'Note (optional)' : 'Reason (required)'} value={note} onChange={(e) => setNote(e.target.value)} maxLength={300} /><div className="flex justify-end gap-2"><Button variant="secondary" onClick={() => setTarget(null)}>Cancel</Button><Button variant={target.approve ? 'primary' : 'danger'} disabled={!target.approve && note.trim().length < 3} loading={m.isPending} onClick={() => m.mutate()}>{target.approve ? 'Approve' : 'Reject'}</Button></div></div></Modal>}</div>
  )
}
