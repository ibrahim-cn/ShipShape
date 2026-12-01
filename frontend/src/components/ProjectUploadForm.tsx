import { useRef, useState, type ChangeEvent, type FormEvent } from 'react'
import type { ProjectUpload } from '../types/projectAnalysis'

const MAX_FILES = 200
const MAX_FILE_BYTES = 512_000
const MAX_TOTAL_BYTES = 5_000_000
const MAX_PROJECT_NAME = 120
const CONTROL_CHAR = /[\x00-\x1f\x7f]/

// ProjectInputService uses Java String.trim() and String.isBlank(), not Unicode trim().
const javaTrim = (value: string) => value.replace(/^[\x00-\x20]+|[\x00-\x20]+$/g, '')
const JAVA_BLANK = /^[\x09-\x0d\x1c-\x20\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]*$/

function normalizePath(value: string) {
  // Browsers percent-escape quotes in multipart filenames. Validate the name Tomcat receives.
  return javaTrim(value).replaceAll('\\', '/').replaceAll('"', '%22').replace(/^(?:\.\/)+/, '')
}

function isSafePath(path: string) {
  return path.length <= 500 && !/^(?:\/|[A-Za-z]:)/.test(path) && !CONTROL_CHAR.test(path)
    && path.split('/').every((part) => part.length <= 255 && !JAVA_BLANK.test(part)
      && part !== '.' && part !== '..')
}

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

  function addFiles(event: ChangeEvent<HTMLInputElement>) {
    const picked = event.currentTarget.files
    if (loading || !picked?.length) return
    edited()
    if (files.length + picked.length > MAX_FILES) {
      setValidationError('Select at most 200 project files.')
    } else {
      const additions = Array.from(picked, (file) => ({ id: nextId.current++, file, path: file.name }))
      setFiles([...files, ...additions])
    }
    event.currentTarget.value = ''
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (loading) return

    if (files.length === 0 || files.length > MAX_FILES) {
      setValidationError('Select between 1 and 200 project files.')
      return
    }
    const oversizedIndex = files.findIndex(({ file }) => file.size > MAX_FILE_BYTES)
    if (oversizedIndex >= 0) {
      setValidationError(`File ${oversizedIndex + 1} exceeds the 512,000-byte limit.`)
      return
    }
    if (totalBytes > MAX_TOTAL_BYTES) {
      setValidationError('The selected files exceed 5,000,000 bytes in total.')
      return
    }

    const name = JAVA_BLANK.test(projectName) ? '' : javaTrim(projectName)
    if (name.length > MAX_PROJECT_NAME || CONTROL_CHAR.test(name)) {
      setValidationError('Use at most 120 characters and no control characters in the project name.')
      return
    }
    const uploads: ProjectUpload[] = []
    const paths = new Set<string>()
    for (const [index, { file, path: rawPath }] of files.entries()) {
      const path = normalizePath(rawPath)
      if (!isSafePath(path)) {
        setValidationError(`File ${index + 1}: use a relative path of at most 500 characters, with non-empty segments of at most 255 characters. Absolute paths, dot segments and control characters are not allowed.`)
        return
      }
      if (paths.has(path)) {
        setValidationError(`File ${index + 1} duplicates another uploaded path.`)
        return
      }
      paths.add(path)
      // Keep a space immediately after an explicit ./ prefix when Java trims the part filename.
      uploads.push({ file, path: path.startsWith(' ') ? `./${path}` : path })
    }

    setValidationError(null)
    void onSubmit(uploads, name)
  }

  return (
    <form className="check-form" onSubmit={handleSubmit} noValidate>
      <label htmlFor="project-files">Add project files</label>
      <input
        id="project-files"
        className="project-file-picker"
        type="file"
        multiple
        onChange={addFiles}
        disabled={loading}
        aria-describedby="project-files-hint"
      />
      <p id="project-files-hint" className="field-hint">
        Select the text files to analyze. Uploads are not executed. Limits: 200 files,
        512,000 bytes per file, and 5,000,000 bytes total.
      </p>
      {files.length > 0 && (
        <>
          <p id="project-selection" className="field-hint">
            {files.length} selected · {totalBytes.toLocaleString('en-US')} bytes.
            Edit the paths relative to the project root, for example <code>config/app.env</code>.
          </p>
          <ol className="project-file-list" aria-label="Selected files">
            {files.map(({ id, path, file }, index) => (
              <li key={id}>
                <label className="header-name" htmlFor={`project-path-${id}`}>
                  Relative path for {file.name} (file {index + 1})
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
                    aria-label={`Remove file ${index + 1}`}
                    disabled={loading}
                    onClick={() => {
                      edited()
                      setFiles(files.filter((item) => item.id !== id))
                    }}
                  >
                    Remove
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
        <button type="submit" disabled={loading}>{loading ? 'Analyzing...' : 'Analyze Project'}</button>
      </div>
      {loading && <p className="field-hint" role="status">Analyzing selected project files…</p>}
    </form>
  )
}

export default ProjectUploadForm
