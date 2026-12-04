export type ReadinessStatus = 'PASS' | 'WARNING' | 'FAIL' | 'NOT_CHECKED' | 'NOT_APPLICABLE' | 'ERROR' | 'UNKNOWN'
export type StatusTone = 'success' | 'warning' | 'failure' | 'neutral'

export function normalizeStatus(status: string | null | undefined): ReadinessStatus {
  const normalized = status?.trim().toUpperCase()

  if (normalized === 'PASS' || normalized === 'WARNING' || normalized === 'FAIL'
    || normalized === 'NOT_CHECKED' || normalized === 'NOT_APPLICABLE' || normalized === 'ERROR') {
    return normalized
  }

  return 'UNKNOWN'
}

export function getStatusTone(status: ReadinessStatus): StatusTone {
  if (status === 'PASS') {
    return 'success'
  }

  if (status === 'WARNING') {
    return 'warning'
  }

  if (status === 'FAIL' || status === 'ERROR') {
    return 'failure'
  }

  return 'neutral'
}
