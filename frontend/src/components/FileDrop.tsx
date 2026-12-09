import { useState } from 'react'
import { Icon } from './ui'

export default function FileDrop({ id, label, hint, multiple, accept, disabled, onPick }: {
  id: string; label: string; hint: string; multiple?: boolean; accept?: string; disabled: boolean; onPick: (files: File[]) => void
}) {
  const [dragging, setDragging] = useState(false)
  return <div className="file-drop" id={`${id}-drop`} data-dragging={dragging && !disabled}
    onDragOver={(event) => {
      event.preventDefault()
      if (event.dataTransfer.types.includes('Files')) {
        event.dataTransfer.dropEffect = disabled ? 'none' : 'copy'
        setDragging(!disabled)
      }
    }}
    onDragLeave={(event) => {
      if (!(event.relatedTarget instanceof Node) || !event.currentTarget.contains(event.relatedTarget)) setDragging(false)
    }}
    onDrop={(event) => {
      event.preventDefault()
      setDragging(false)
      if (!disabled && event.dataTransfer.files.length) onPick(Array.from(event.dataTransfer.files))
    }}>
    <span className="icon-tile"><Icon name="upload" /></span>
    <div className="file-drop-copy">
      <strong>{multiple ? 'Drop files here' : 'Drop a ZIP archive here'}</strong>
      <p id={`${id}-hint`}>{hint}</p>
    </div>
    <div className="picker-control">
      <input id={id} className="visually-hidden" aria-label={label} aria-describedby={`${id}-hint`} type="file" accept={accept} multiple={multiple} disabled={disabled}
        onChange={(event) => {
          const files = Array.from(event.currentTarget.files ?? [])
          if (!disabled && files.length) onPick(files)
          event.currentTarget.value = ''
        }} />
      <label htmlFor={id} className="button button-secondary">{multiple ? 'Choose files' : 'Choose ZIP'}</label>
    </div>
  </div>
}
