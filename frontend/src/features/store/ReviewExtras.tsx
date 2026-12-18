import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, toApiError } from '../../services/apiClient'
import SecureImage from '../../components/SecureImage'
import { Alert, Button, Spinner } from '../../components/ui'
import { Modal, useToast } from '../../components/feedback'

const d = <T,>(p: Promise<{ data: T }>) => p.then((r) => r.data)
interface VoteResult { reviewId: string; helpfulCount: number; notHelpfulCount: number; myVote: boolean | null }
interface Img { id: string; reviewId: string; contentType: string; sizeBytes: number; sortOrder: number }

/** Public photo strip of a published review. */
export function ReviewPhotos({ reviewId, imageIds }: { reviewId: string; imageIds: string[] }) {
  if (!imageIds?.length) return null
  return <div className="mt-2 flex flex-wrap gap-2">{imageIds.map((i) => <SecureImage key={i} isPublic path={`/api/catalog/reviews/${reviewId}/images/${i}/file`} alt="Photo from the reviewer" className="h-20 w-20 rounded-lg" />)}</div>
}

/** Helpful / not helpful. Counts are public; voting needs a signed-in customer (not the author). */
export function HelpfulVotes({ reviewId, productId, helpful, notHelpful, canVote }: { reviewId: string; productId: string; helpful: number; notHelpful: number; canVote: boolean }) {
  const qc = useQueryClient(); const toast = useToast()
  const mine = useQuery({ queryKey: ['my-votes', productId], queryFn: () => d(api.get<Record<string, boolean>>('/api/customer/reviews/votes', { params: { productId } })), enabled: canVote })
  const [counts, setCounts] = useState<{ h: number; n: number } | null>(null)
  const vote = useMutation({ mutationFn: (v: boolean | null) => v === null ? d(api.delete<VoteResult>(`/api/customer/reviews/${reviewId}/vote`)) : d(api.put<VoteResult>(`/api/customer/reviews/${reviewId}/vote`, { helpful: v })),
    onSuccess: (r) => { setCounts({ h: r.helpfulCount, n: r.notHelpfulCount }); qc.invalidateQueries({ queryKey: ['my-votes', productId] }) }, onError: (e) => toast('error', toApiError(e).message) })
  const my = mine.data?.[reviewId]; const h = counts?.h ?? helpful; const n = counts?.n ?? notHelpful
  const btn = (on: boolean, label: string, count: number, value: boolean) => (
    <button type="button" disabled={!canVote || vote.isPending} aria-pressed={on} aria-label={`${label} (${count})`} onClick={() => vote.mutate(on ? null : value)}
      className={`rounded-full border px-3 py-1 text-xs ${on ? 'border-indigo-600 bg-indigo-50 text-indigo-700' : 'border-slate-300 text-slate-600'} ${canVote ? 'hover:border-indigo-400' : 'opacity-70'}`}>{value ? '👍' : '👎'} {label} · {count}</button>
  )
  return <div className="mt-2 flex flex-wrap items-center gap-2 text-xs text-slate-500"><span>Was this helpful?</span>{btn(my === true, 'Helpful', h, true)}{btn(my === false, 'Not helpful', n, false)}{!canVote && <span>Sign in as a customer to vote</span>}</div>
}

/** The author adds up to 3 photos to their own review. A new photo on a published review sends it back for a quick check. */
export function MyReviewPhotos({ reviewId, onClose }: { reviewId: string; onClose: () => void }) {
  const qc = useQueryClient(); const toast = useToast(); const file = useRef<HTMLInputElement>(null)
  const q = useQuery({ queryKey: ['my-review-images', reviewId], queryFn: () => d(api.get<Img[]>(`/api/customer/reviews/${reviewId}/images`)) })
  const done = () => { qc.invalidateQueries({ queryKey: ['my-review-images', reviewId] }); qc.invalidateQueries({ queryKey: ['reviews'] }) }
  const up = useMutation({ mutationFn: (f: File) => { const fd = new FormData(); fd.append('file', f); return d(api.post<Img>(`/api/customer/reviews/${reviewId}/images`, fd)) }, onSuccess: () => { done(); toast('success', 'Photo added. It shows once the review is approved.') }, onError: (e) => toast('error', toApiError(e).message) })
  const del = useMutation({ mutationFn: (id: string) => api.delete(`/api/customer/reviews/${reviewId}/images/${id}`), onSuccess: done, onError: (e) => toast('error', toApiError(e).message) })
  const pick = (f?: File) => { if (!f) return; if (!['image/png', 'image/jpeg', 'image/webp'].includes(f.type)) return toast('error', 'Only PNG, JPEG or WebP photos'); if (f.size > 5 * 1024 * 1024) return toast('error', 'The photo is larger than 5 MB'); up.mutate(f) }
  return (
    <Modal title="Photos on your review" onClose={onClose}><div className="space-y-3 text-sm">
      {q.isLoading ? <Spinner /> : <div className="flex flex-wrap gap-3">{q.data?.map((i) => <div key={i.id} className="text-center"><SecureImage path={`/api/customer/reviews/${reviewId}/images/${i.id}/file`} alt="Your photo" className="h-24 w-24 rounded-lg" /><button className="mt-1 text-xs text-red-600 hover:underline" aria-label="Remove photo" onClick={() => del.mutate(i.id)}>Remove</button></div>)}{q.data?.length === 0 && <p className="text-slate-500">No photos yet.</p>}</div>}
      {q.error && <Alert>{toApiError(q.error).message}</Alert>}
      <input ref={file} type="file" accept="image/png,image/jpeg,image/webp" className="hidden" aria-label="Choose a photo" onChange={(e) => { pick(e.target.files?.[0]); e.target.value = '' }} />
      <div className="flex items-center justify-between"><p className="text-xs text-slate-500">Up to 3 photos, PNG, JPEG or WebP, 5 MB each.</p><Button loading={up.isPending} disabled={(q.data?.length ?? 0) >= 3} onClick={() => file.current?.click()}>Add a photo</Button></div></div></Modal>
  )
}

/** Moderator: the photos on a review, shown before the review is approved. */
export function ModerationPhotos({ reviewId }: { reviewId: string }) {
  const q = useQuery({ queryKey: ['mod-images', reviewId], queryFn: () => d(api.get<Img[]>(`/api/admin/reviews/${reviewId}/images`)) })
  if (!q.data?.length) return null
  return <div className="mt-1 flex gap-1">{q.data.map((i) => <SecureImage key={i.id} path={`/api/admin/reviews/${reviewId}/images/${i.id}/file`} alt="Review photo" className="h-12 w-12 rounded" />)}</div>
}
