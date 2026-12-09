import { useState, type FormEvent } from 'react'
import { Icon } from './ui'

interface UrlCheckFormProps {
  onSubmit: (url: string) => void | Promise<void>
  onEdit: () => void
  loading: boolean
}

function UrlCheckForm({ onSubmit, onEdit, loading }: UrlCheckFormProps) {
  const [url, setUrl] = useState('')
  const [validationError, setValidationError] = useState<string | null>(null)

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()

    const trimmedUrl = url.trim()

    if (trimmedUrl === '') {
      setValidationError('Enter a website URL to check.')
      return
    }

    setValidationError(null)
    void onSubmit(trimmedUrl)
  }

  return (
    <form className="check-form" onSubmit={handleSubmit} noValidate>
      <label htmlFor="website-url">Website URL</label>
      <div className="input-row">
        <input
          id="website-url"
          name="url"
          type="url"
          value={url}
          onChange={(event) => { setUrl(event.target.value); setValidationError(null); onEdit() }}
          placeholder="https://example.com"
          autoComplete="url"
          spellCheck={false}
          disabled={loading}
          aria-invalid={validationError ? true : undefined}
          aria-describedby={validationError ? 'website-hint url-error' : 'website-hint'}
        />
        <button className="button button-primary" type="submit" disabled={loading}>
          {loading ? 'Checking...' : 'Check Website'}<Icon name="arrow" />
        </button>
      </div>
      <p className="field-hint" id="website-hint">ShipShape checks the response headers. Private or internal targets are rejected.</p>
      {validationError && (
        <p className="field-error" id="url-error" role="alert">
          {validationError}
        </p>
      )}
    </form>
  )
}

export default UrlCheckForm
