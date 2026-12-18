import type { ReactNode } from 'react'
import { Spinner } from './ui'

export interface Column<T> { header: string; cell: (row: T) => ReactNode; className?: string }

export function DataTable<T>({ columns, rows, loading, empty = 'Nothing to show yet.', rowKey }:
  { columns: Column<T>[]; rows: T[] | undefined; loading?: boolean; empty?: string; rowKey: (r: T) => string }) {
  if (loading) return <Spinner />
  if (!rows || rows.length === 0) return <div className="rounded-lg border border-dashed border-slate-300 p-8 text-center text-sm text-slate-500">{empty}</div>
  return (
    <div className="overflow-x-auto rounded-lg border border-slate-200 bg-white">
      <table className="min-w-full divide-y divide-slate-200 text-sm">
        <thead className="bg-slate-50 text-left text-xs font-semibold uppercase tracking-wide text-slate-500">
          <tr>{columns.map((c) => <th key={c.header} scope="col" className="px-4 py-3">{c.header}</th>)}</tr>
        </thead>
        <tbody className="divide-y divide-slate-100">
          {rows.map((r) => (
            <tr key={rowKey(r)} className="hover:bg-slate-50">
              {columns.map((c) => <td key={c.header} className={`px-4 py-3 align-top ${c.className ?? ''}`}>{c.cell(r)}</td>)}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

export function Pagination({ page, size, total, onPage }: { page: number; size: number; total: number; onPage: (p: number) => void }) {
  const pages = Math.max(1, Math.ceil(total / size))
  return (
    <div className="flex items-center justify-between pt-3 text-sm text-slate-600">
      <span>{total === 0 ? 'No results' : `Showing ${page * size + 1}–${Math.min((page + 1) * size, total)} of ${total}`}</span>
      <div className="flex items-center gap-2">
        <button className="rounded border border-slate-300 px-3 py-1 disabled:opacity-40" disabled={page === 0} onClick={() => onPage(page - 1)}>Previous</button>
        <span>Page {page + 1} / {pages}</span>
        <button className="rounded border border-slate-300 px-3 py-1 disabled:opacity-40" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>Next</button>
      </div>
    </div>
  )
}