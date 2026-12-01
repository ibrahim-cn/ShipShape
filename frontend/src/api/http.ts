export class ApiError extends Error {
  readonly status: number

  constructor(message: string, status: number) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

async function readJson(response: Response): Promise<unknown> {
  const contentType = response.headers.get('content-type') ?? ''

  if (!contentType.includes('application/json')) {
    return null
  }

  try {
    return await response.json()
  } catch {
    return null
  }
}

function getErrorMessage(payload: unknown, status: number): string {
  if (payload && typeof payload === 'object' && 'error' in payload) {
    const error = (payload as { error?: unknown }).error

    if (typeof error === 'string' && error.trim() !== '') {
      return error
    }
  }

  return `Request failed with HTTP ${status}.`
}

async function post(path: string, body: string | FormData): Promise<unknown> {
  let response: Response
  const json = typeof body === 'string'
  const headers: Record<string, string> = { Accept: 'application/json' }
  if (json) {
    headers['Content-Type'] = 'application/json'
  }

  try {
    response = await fetch(path, { method: 'POST', headers, body })
  } catch {
    throw new ApiError(
      'Could not reach the ShipShape backend. Make sure it is running on port 8080.',
      0,
    )
  }

  if (!response.ok) {
    // An upload error may come from a proxy; don't render arbitrary response text.
    const payload = json ? await readJson(response) : null
    throw new ApiError(getErrorMessage(payload, response.status), response.status)
  }

  const payload = await readJson(response)
  if (!payload || typeof payload !== 'object') {
    throw new ApiError('The backend returned an unexpected response.', response.status)
  }

  return payload
}

export async function postJson<T>(path: string, body: unknown): Promise<T> {
  return (await post(path, JSON.stringify(body))) as T
}

export function postFormData(path: string, body: FormData): Promise<unknown> {
  return post(path, body)
}
