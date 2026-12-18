import { useEffect, useRef } from 'react'
import { Chart as ChartJS, type ChartConfiguration, registerables } from 'chart.js'

ChartJS.register(...registerables)

/** Thin chart.js wrapper (PrimeReact 11 no longer ships a Chart component). Re-creates the chart when data changes and destroys it on unmount. */
export function Chart({ type, data, options, style }: { type: ChartConfiguration['type']; data: ChartConfiguration['data']; options?: ChartConfiguration['options']; style?: React.CSSProperties }) {
  const ref = useRef<HTMLCanvasElement>(null)
  useEffect(() => {
    if (!ref.current) return
    const c = new ChartJS(ref.current, { type, data, options })
    return () => c.destroy()
  }, [type, data, options])
  return <div style={style}><canvas ref={ref} role="img" aria-label="Chart" /></div>
}