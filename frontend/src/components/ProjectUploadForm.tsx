import { useRef, useState, type FormEvent } from 'react'
import type { ProjectUpload } from '../types/projectAnalysis'
import { FILE_LIMIT, validateFiles } from '../utils/projectIntake'
import FileDrop from './FileDrop'
import { Icon } from './ui'

interface ProjectUploadFormProps {
  onSubmit: (uploads: ProjectUpload[], projectName: string) => void | Promise<void>
  onEdit: () => void
  loading: boolean
}

function ProjectUploadForm({ onSubmit, onEdit, loading }: ProjectUploadFormProps) {
  const nextId = useRef(0)
  const [files, setFiles] = useState<(ProjectUpload & { id: number })[]>([])
  const [projectName, setProjectName] = useState('')
  const [validationError, setValidationError] = useState<string | null>(null)
  const totalBytes = files.reduce((total, { file }) => total + file.size, 0)

  function edited() {
    setValidationError(null)
    onEdit()
  }

  function addFiles(picked: File[]) {
    if (loading || !picked.length) return
    edited()
    if (files.length + picked.length > FILE_LIMIT) {
      setValidationError('Select at most 200 project files.')
    } else {
      const additions = picked.map((file) => ({ id: nextId.current++, file, path: file.name }))
      setFiles((current) => [...current, ...additions])
    }
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (loading) return

    const result = validateFiles(files, projectName)
    if ('error' in result) { setValidationError(result.error); return }
    setValidationError(null)
    void onSubmit(result.uploads, result.name)
  }

  return (
    <form className="check-form" onSubmit={handleSubmit} noValidate>
      <FileDrop id="project-files" label="Add project files" multiple disabled={loading} onPick={addFiles}
        hint="Up to 200 files, 512,000 bytes per file and 5,000,000 bytes total. Files are never executed." />
      {files.length > 0 && (
        <>
          <div className="selection-heading"><strong>Selected files</strong><span id="project-selection" className="field-hint" aria-live="polite">{files.length} selected · {totalBytes.toLocaleString('en-US')} bytes</span></div>
          <p className="field-hint">Edit the paths relative to the project root, for example <code>config/app.env</code>.</p>
          <ol className="project-file-list" aria-label="Selected files">
            {files.map(({ id, path, file }, index) => (
              <li key={id}>
                <label className="header-name" htmlFor={`project-path-${id}`}>
                  Relative path for <span className="mono">{file.name}</span> (file {index + 1})
                </label>
                <div className="input-row">
                  <input
                    id={`project-path-${id}`}
                    type="text"
                    spellCheck={false}
                    value={path}
                    disabled={loading}
                    onChange={(event) => {
                      const next = event.target.value
                      edited()
                      setFiles(files.map((item) => item.id === id ? { ...item, path: next } : item))
                    }}
                  />
                  <button
                    type="button"
                    className="button button-quiet"
                    aria-label={`Remove file ${index + 1}`}
                    disabled={loading}
                    onClick={() => {
                      edited()
                      setFiles(files.filter((item) => item.id !== id))
                    }}
                  >
                    <Icon name="close" /> Remove
                  </button>
                </div>
              </li>
            ))}
          </ol>
        </>
      )}
      <label htmlFor="project-name">Project name (optional)</label>
      <div className="input-row">
        <input
          id="project-name"
          type="text"
          placeholder="e.g. release-candidate"
          value={projectName}
          disabled={loading}
          onChange={(event) => {
            edited()
            setProjectName(event.target.value)
          }}
        />
      </div>
      {validationError && <p className="field-error" role="alert">{validationError}</p>}
      <div className="form-actions">
        <button className="button button-primary" type="submit" disabled={loading}>{loading ? 'Analyzing...' : 'Analyze Project'}<Icon name="arrow" /></button>
      </div>
    </form>
  )
}

export default ProjectUploadForm
