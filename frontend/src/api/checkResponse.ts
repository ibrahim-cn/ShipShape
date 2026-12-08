import type { DockerfileAnalysisResponse } from '../types/dockerfileAnalysis'
import { PROJECT_STATUSES } from '../types/projectAnalysis.ts'
import type { WebsiteCheckResponse } from '../types/websiteCheck'

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

const isStatus = (value: unknown) => PROJECT_STATUSES.some((status) => status === value)
const isOptionalString = (value: unknown) => value == null || typeof value === 'string'
const isOptionalNumber = (value: unknown) => value == null || (typeof value === 'number' && Number.isFinite(value))

export function isCheckResult(value: unknown): value is DockerfileAnalysisResponse & Record<string, unknown> {
  return isRecord(value) && isStatus(value.overallStatus) && Array.isArray(value.findings)
    && value.findings.every((item: unknown) => isRecord(item) && typeof item.name === 'string'
      && isStatus(item.status) && typeof item.explanation === 'string' && typeof item.suggestedAction === 'string'
      && isOptionalString(item.severity))
}

export function isWebsiteResult(value: unknown): value is WebsiteCheckResponse {
  return isCheckResult(value) && typeof value.url === 'string' && typeof value.reachable === 'boolean'
    && typeof value.httpsEnabled === 'boolean' && isOptionalNumber(value.httpStatusCode)
    && isOptionalNumber(value.responseTimeMs) && isOptionalString(value.submittedUrlScheme)
    && isOptionalString(value.finalUrlScheme) && Array.isArray(value.securityHeaders)
    && value.securityHeaders.every((item: unknown) => isRecord(item) && typeof item.headerName === 'string'
      && typeof item.present === 'boolean' && isOptionalString(item.value))
}
