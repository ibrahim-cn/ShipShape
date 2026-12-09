import { useState } from 'react'
import { NAME_LIMIT, ZIP_BYTES, projectName } from '../utils/projectIntake'
import FileDrop from './FileDrop'
import { Icon } from './ui'

export default function ProjectZipForm({ onSubmit, onEdit, loading }: {
  onSubmit: (archive: File, projectName: string) => void; onEdit: () => void; loading: boolean
}) {
  const [file, setFile] = useState<File>()
  const [name, setName] = useState('')
  const [error, setError] = useState('')
  const oversized = file !== undefined && file.size > ZIP_BYTES

  function chooseArchive(files: File[]) {
    onEdit()
    if (files.length !== 1) { setError('Select just one ZIP archive.'); return }
    setError('')
    setFile(files[0])
  }

  return (
      <form className="check-form" onSubmit={event => {
        event.preventDefault()
        if (loading || !file || oversized) return
        if (projectName(name) === null) { setError('Use at most 120 characters and no control characters in the project name.'); return }
        setError('')
        onSubmit(file, name)
      }}>
        <FileDrop id="project-zip" label="ZIP archive" accept=".zip,application/zip" disabled={loading}
          hint="One ZIP up to 1,000,000 bytes. Files are inspected without extraction to disk."
          onPick={chooseArchive} />
        {file && <div className="header-row selected-archive"><div className="header-main"><strong className="mono">{file.name}</strong><span className="header-value">{file.size.toLocaleString('en-US')} bytes</span></div>
          <button className="button button-quiet" type="button" disabled={loading} onClick={() => { setFile(undefined); setError(''); onEdit() }}><Icon name="close" /> Remove archive</button></div>}
        {oversized && <p className="field-error" role="alert">The ZIP is too large. Choose an archive up to 1,000,000 bytes.</p>}
        <label htmlFor="zip-name">ZIP project name (optional)</label>
        <div className="input-row"><input id="zip-name" value={name} maxLength={NAME_LIMIT} disabled={loading} placeholder="e.g. release-candidate"
          onChange={event => { setName(event.target.value); setError(''); onEdit() }} /></div>
        {error && <p className="field-error" role="alert">{error}</p>}
        <div className="form-actions"><button className="button button-primary" type="submit" disabled={!file || oversized || loading}>{loading ? 'Analyzing...' : 'Analyze ZIP'}<Icon name="arrow" /></button></div>
      </form>
  )
}
