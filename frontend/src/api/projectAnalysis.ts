import { ApiError, postFormData } from './http.ts'
import { FILE_ANALYSIS_STATUSES, PROJECT_STATUSES } from '../types/projectAnalysis.ts'
import type { ProjectAnalysisResponse, ProjectUpload } from '../types/projectAnalysis'

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

const isText = (value: unknown) => typeof value === 'string'
const isOptionalText = (value: unknown) => value == null || isText(value)
const isTextList = (value: unknown) => Array.isArray(value) && value.every(isText)
const isStatus = (value: unknown) => PROJECT_STATUSES.some((status) => status === value)
const isCount = (value: unknown) => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0

function isAdvisory(value: unknown) {
  return value == null || (isRecord(value) && isText(value.id) && isText(value.ecosystem)
    && isText(value.packageName) && isText(value.version) && isText(value.scope) && isText(value.sourceUrl))
}

function isProjectResult(value: unknown): value is ProjectAnalysisResponse {
  return isRecord(value)
    && isText(value.projectName)
    && isStatus(value.overallStatus)
    && typeof value.coverageComplete === 'boolean'
    && isTextList(value.implementedModules)
    && isTextList(value.incompleteModules)
    && isTextList(value.notCheckedModules)
    && isTextList(value.limitations)
    && Array.isArray(value.modules)
    && value.modules.every((item: unknown) => isRecord(item)
      && isText(item.module) && isStatus(item.status) && isCount(item.findingCount))
    && Array.isArray(value.inventory)
    && value.inventory.every((item: unknown) => isRecord(item)
      && isText(item.path) && isText(item.type) && isCount(item.sizeBytes)
      && FILE_ANALYSIS_STATUSES.some((status) => status === item.analysisStatus))
    && Array.isArray(value.findings)
    && value.findings.every((item: unknown) => isRecord(item)
      && isText(item.name) && isStatus(item.status) && isText(item.severity)
      && isText(item.explanation) && isText(item.suggestedAction)
      && isOptionalText(item.ruleId) && isOptionalText(item.category)
      && isOptionalText(item.recommendation) && isOptionalText(item.filePath)
      && (item.lineNumber == null || isCount(item.lineNumber))
      && isOptionalText(item.serviceIdentifier) && isAdvisory(item.advisory) && isTextList(item.limitations))
}

export async function analyzeProjectFiles(
  uploads: ProjectUpload[], projectName: string,
): Promise<ProjectAnalysisResponse> {
  const body = new FormData()
  for (const { file, path } of uploads) {
    body.append('files', file, path)
  }
  if (projectName) body.append('projectName', projectName)

  return submit('/api/projects/analyze/files', body)
}

export function analyzeProjectZip(archive: File, projectName: string): Promise<ProjectAnalysisResponse> {
  const body = new FormData()
  body.append('archive', archive)
  if (projectName) body.append('projectName', projectName)
  return submit('/api/projects/analyze/zip', body)
}

async function submit(path: string, body: FormData): Promise<ProjectAnalysisResponse> {
  const result = await postFormData(path, body)
  if (!isProjectResult(result)) {
    throw new ApiError('The backend returned an unexpected project analysis response.', 200)
  }
  return result
}
