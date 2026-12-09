import { useId, useRef, type ReactNode } from 'react'
import { getStatusTone, normalizeStatus, type StatusTone } from '../utils/status'

const paths = {
  overview: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  globe: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0ZM2 12h20M12 2c5 5 5 15 0 20-5-5-5-15 0-20Z',
  terminal: 'M3 5h18v14H3z M7 9l3 3-3 3m6 0h4',
  files: 'M4 7h6l2 2h8v11H4z M7 7V4h12v5',
  layers: 'm12 3 9 5-9 5-9-5 9-5Zm-9 9 9 5 9-5M3 16l9 5 9-5',
  key: 'M14 9a4 4 0 1 1-8 0 4 4 0 0 1 8 0Zm-1 3 7 7m-3-3 2-2',
  sliders: 'M6 3v7m0 4v7m6-18v12m0 4v2m6-18v3m0 4v11M3 10h6m0 5h6m0-9h6',
  ignore: 'M5 4h14v16H5zM9 8h6m-6 4h6m-6 4h3',
  spring: 'M20 4c-1 8-3 14-10 14-3 0-5-2-5-5 0-6 8-6 15-9ZM5 20l10-9',
  package: 'm12 3 9 5v8l-9 5-9-5V8l9-5ZM3 8l9 5 9-5m-9 5v8',
  pulse: 'M3 12h4l3-6 4 12 3-6h4',
  pipeline: 'M4 4h6v6H4z M14 14h6v6h-6z M7 10v7h7m3-3V7h-7',
  shield: 'M12 3 4 6v5c0 5 3 8 8 10 5-2 8-5 8-10V6l-8-3Zm-3 9 2 2 4-4',
  arrow: 'M4 12h15m-6-6 6 6-6 6',
  back: 'M20 12H5m6-6-6 6 6 6',
  upload: 'M5 16v4h14v-4M12 16V4m-5 5 5-5 5 5',
  download: 'M5 16v4h14v-4M12 4v12m-5-5 5 5 5-5',
  sun: 'M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0ZM12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19m0-14-1.5 1.5m-11 11L5 19',
  moon: 'M20.5 14a8.5 8.5 0 0 1-10.5-10.5A8.5 8.5 0 1 0 20.5 14Z',
  info: 'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0ZM12 11v6m0-10v.1',
  alert: 'M12 3 2 20h20L12 3Zm0 6v5m0 3v.1',
  check: 'm5 12 4 4L19 6',
  close: 'm6 6 12 12M18 6 6 18',
  chevron: 'm7 10 5 5 5-5',
} as const

export type IconName = keyof typeof paths

export function Icon({ name, className }: { name: IconName; className?: string }) {
  return <svg className={className ? `icon ${className}` : 'icon'} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={paths[name]} /></svg>
}

export function Badge({ status, tone }: { status: string; tone?: StatusTone }) {
  return <span className={`badge badge-${tone ?? getStatusTone(normalizeStatus(status))}`}>{status}</span>
}

export function PageHeader({ title, intro, icon }: { title: string; intro: string; icon: IconName }) {
  return <header className="page-heading">
    <div className="page-kicker"><span className="icon-tile"><Icon name={icon} /></span> Analysis workspace</div>
    <h1 tabIndex={-1}>{title}</h1>
    <p>{intro}</p>
  </header>
}

export function Card({ title, intro, children, className = '' }: {
  title: string; intro?: string; children: ReactNode; className?: string
}) {
  const heading = useId()
  return <section className={`ui-card ${className}`} aria-labelledby={heading}>
    <header className="card-heading"><h2 id={heading}>{title}</h2>{intro && <p>{intro}</p>}</header>
    {children}
  </section>
}

export function WorkflowState({ kind, title, children, icon = 'info' }: {
  kind: 'empty' | 'loading' | 'error'; title: string; children: ReactNode; icon?: IconName
}) {
  return <div className={`workflow-state state-${kind}`} role={kind === 'error' ? 'alert' : kind === 'loading' ? 'status' : undefined}>
    {kind === 'loading' ? <span className="spinner" aria-hidden="true" /> : <span className="icon-tile"><Icon name={kind === 'error' ? 'alert' : icon} /></span>}
    <div><strong>{title}</strong><div className="state-description">{children}</div></div>
  </div>
}

export function InfoDialog({ label, title, children }: { label: string; title: string; children: ReactNode }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const opener = useRef<HTMLButtonElement>(null)
  const heading = useId()
  return <>
    <button className="button button-quiet" type="button" ref={opener} onClick={() => dialog.current?.showModal()}><Icon name="info" />{label}</button>
    <dialog className="ui-dialog" ref={dialog} aria-labelledby={heading} onClose={() => opener.current?.focus()}>
      <div className="dialog-heading"><h3 id={heading}>{title}</h3><form method="dialog"><button className="button icon-button" aria-label="Close dialog" autoFocus><Icon name="close" /></button></form></div>
      {children}
    </dialog>
  </>
}
