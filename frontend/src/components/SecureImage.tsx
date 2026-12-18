import { useEffect, useState } from 'react'
import { api } from '../services/apiClient'

/**
 * Shows an image from the catalogue. Public (published) images use a plain URL so the browser can cache them;
 * private ones (drafts, review queue) are fetched with the bearer token and shown from an object URL.
 */
export default function SecureImage({ path, alt, isPublic = false, className = '' }: { path?: string | null; alt: string; isPublic?: boolean; className?: string }) {
  const [src, setSrc] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    if (!path) return
    setFailed(false)
    if (isPublic) { setSrc(`${api.defaults.baseURL}${path}`); return }
    let url: string | null = null; let cancelled = false
    api.get<Blob>(path, { responseType: 'blob' }).then((r) => { if (cancelled) return; url = URL.createObjectURL(r.data); setSrc(url) }).catch(() => !cancelled && setFailed(true))
    return () => { cancelled = true; if (url) URL.revokeObjectURL(url) }
  }, [path, isPublic])
  if (!path || failed) return <div role="img" aria-label={alt} className={`flex items-center justify-center bg-slate-100 text-xs text-slate-400 ${className}`}>No image</div>
  if (!src) return <div className={`animate-pulse bg-slate-100 ${className}`} aria-hidden />
  return <img src={src} alt={alt} loading="lazy" className={`object-cover ${className}`} onError={() => setFailed(true)} />
}
