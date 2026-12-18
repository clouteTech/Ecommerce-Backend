import { useEffect, useMemo } from 'react'
import { RouterProvider } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { makeRouter } from '../routes'
import { useAppDispatch } from '../store'
import { clearSession, setSession } from '../store/authSlice'
import { ToastProvider } from '../components/feedback'
import { restoreSession } from '../services/authApi'
import { setAuthFailureHandler, setAccessToken } from '../services/apiClient'

const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } } })

export default function App() {
  const dispatch = useAppDispatch()
  const router = useMemo(() => makeRouter(), [])

  useEffect(() => {
    // A page reload loses the in-memory access token; the HttpOnly refresh cookie restores it.
    restoreSession().then((r) => (r?.user ? dispatch(setSession(r.user)) : dispatch(clearSession())))
    setAuthFailureHandler(() => {
      setAccessToken(null)
      queryClient.clear()
      dispatch(clearSession())
      router.navigate('/login')
    })
  }, [dispatch, router])

  return (
    <QueryClientProvider client={queryClient}>
      <ToastProvider><RouterProvider router={router} /></ToastProvider>
    </QueryClientProvider>
  )
}