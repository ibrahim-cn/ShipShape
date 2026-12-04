export class ApiError extends Error {
  readonly status: number

  constructor(message: string, status: number) {
    super(message)
    this.name = 'ApiError'
    this.status = status
  }
}

async function readJson(response: Response): Promise<unknown> {
  const contentType = response.headers.get('content-type')?.split(';', 1)[0].trim().toLowerCase()

  if (contentType !== 'application/json') {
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

    if (typeof error === 'string' && error.trim() !== '' && error.length <= 256 && !/[\x00-\x1f\x7f]/.test(error)) {
      return error.trim()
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
      'Could not reach the ShipShape service. Check your connection and try again.',
      0,
    )
  }

  if (!response.ok) {
    // Only use the API's JSON envelope; never render a proxy's arbitrary error page.
    const payload = await readJson(response)
    throw new ApiError(getErrorMessage(payload, response.status), response.status)
  }

  const payload = await readJson(response)
  if (!payload || typeof payload !== 'object') {
    throw new ApiError('The backend returned an unexpected response.', response.status)
  }

  return payload
}

export async function postJson<T>(path: string, body: unknown, validate: (value: unknown) => value is T): Promise<T> {
  const result = await post(path, JSON.stringify(body))
  if (!validate(result)) throw new ApiError('The backend returned an unexpected analysis response.', 200)
  return result
}

export function postFormData(path: string, body: FormData): Promise<unknown> {
  return post(path, body)
}
