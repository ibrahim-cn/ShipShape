import type { Finding } from './finding'

export const PROJECT_STATUSES = [
  'PASS', 'WARNING', 'FAIL', 'NOT_CHECKED', 'NOT_APPLICABLE', 'ERROR',
] as const

export type ProjectStatus = (typeof PROJECT_STATUSES)[number]

export interface ProjectUpload {
  file: File
  path: string
}

export interface ProjectFinding extends Finding {
  ruleId: string | null
  category: string | null
  status: ProjectStatus
  severity: string
  recommendation: string | null
  filePath: string | null
  lineNumber: number | null
  serviceIdentifier: string | null
  advisory?: {
    id: string
    ecosystem: string
    packageName: string
    version: string
    scope: string
    sourceUrl: string
  }
  limitations: string[]
}

export const FILE_ANALYSIS_STATUSES = ['ANALYZED', 'PARSE_ERROR', 'UNSUPPORTED', 'NOT_ANALYZED'] as const

export interface ProjectAnalysisResponse {
  projectName: string
  overallStatus: ProjectStatus
  coverageComplete: boolean
  implementedModules: string[]
  incompleteModules: string[]
  notCheckedModules: string[]
  modules: { module: string; status: ProjectStatus; findingCount: number }[]
  inventory: {
    path: string
    type: string
    sizeBytes: number
    analysisStatus: (typeof FILE_ANALYSIS_STATUSES)[number]
  }[]
  findings: ProjectFinding[]
  limitations: string[]
}
