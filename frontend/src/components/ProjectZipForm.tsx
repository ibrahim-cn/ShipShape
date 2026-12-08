import { useState } from 'react'

export default function ProjectZipForm({ onSubmit, onEdit, loading }: {
  onSubmit: (archive: File, projectName: string) => void; onEdit: () => void; loading: boolean
}) {
  const [file, setFile] = useState<File>()
  const [name, setName] = useState('')
  const oversized = file !== undefined && file.size > 1_000_000
  return (
    <details className="result-card">
      <summary>Upload a ZIP instead</summary>
      <form className="check-form" onSubmit={event => {
        event.preventDefault()
        if (!loading && file && !oversized) onSubmit(file, name)
      }}>
        <label htmlFor="project-zip">ZIP archive</label>
        <p className="field-hint" id="zip-limit">One ZIP up to 1,000,000 bytes. Files are inspected without extraction to disk.</p>
        <input id="project-zip" type="file" accept=".zip,application/zip" disabled={loading} aria-describedby="zip-limit"
          onChange={event => { setFile(event.target.files?.[0]); onEdit() }} />
        {oversized && <p className="field-error" role="alert">The ZIP is too large.</p>}
        <label htmlFor="zip-name">ZIP project name (optional)</label>
        <div className="input-row"><input id="zip-name" value={name} maxLength={120} disabled={loading}
          onChange={event => { setName(event.target.value); onEdit() }} /></div>
        <div className="form-actions"><button type="submit" disabled={!file || oversized || loading}>Analyze ZIP</button></div>
      </form>
    </details>
  )
}
