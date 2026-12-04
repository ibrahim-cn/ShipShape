import type { DockerfileAnalysisResponse } from '../types/dockerfileAnalysis'
import type { Finding } from '../types/finding'
import type { ProjectAnalysisResponse, ProjectFinding } from '../types/projectAnalysis'
import type { WebsiteCheckResponse } from '../types/websiteCheck'
import { scoreReadiness } from './readinessScore.ts'

export type ResultSnapshot<T> = { result: T; analyzedAt: string }
export type ReportSource =
  | ({ type: 'project' } & ResultSnapshot<ProjectAnalysisResponse>)
  | ({ type: 'dockerfile' } & ResultSnapshot<DockerfileAnalysisResponse>)
  | ({ type: 'website' } & ResultSnapshot<WebsiteCheckResponse>)

export const MAX_REPORT_BYTES = 4 * 1024 * 1024

function summary(finding: Finding) {
  return { name: finding.name, status: finding.status, severity: finding.severity ?? 'UNSPECIFIED',
    explanation: finding.explanation, recommendation: finding.suggestedAction }
}

function projectFinding(finding: ProjectFinding) {
  const a = finding.advisory
  return { ...summary(finding), ruleId: finding.ruleId, category: finding.category,
    recommendation: finding.recommendation || finding.suggestedAction, path: finding.filePath,
    line: finding.lineNumber, limitations: finding.limitations,
    advisory: a && { id: a.id, ecosystem: a.ecosystem, packageName: a.packageName, version: a.version, scope: a.scope,
      sourceUrl: /^[A-Z][A-Za-z0-9_-]{2,119}$/.test(a.id) && a.sourceUrl === `https://osv.dev/vulnerability/${a.id}`
        ? a.sourceUrl : undefined } }
}

export function makeReport(source: ReportSource) {
  const common = { schemaVersion: 1, analysisType: source.type, analyzedAt: source.analyzedAt,
    overallStatus: source.result.overallStatus }
  if (source.type === 'project') {
    const r = source.result
    const score = scoreReadiness(r)
    return { ...common, coverage: { complete: r.coverageComplete, percentage: score.coverage,
      coveredModules: score.covered, applicableModules: score.eligible,
      incompleteModules: r.incompleteModules, notCheckedModules: r.notCheckedModules },
    readiness: { score: score.score, state: score.state, nextActions: score.nextActions },
    modules: r.modules.map(({ module, status, findingCount }) => ({ module, status, findingCount })),
    inventory: r.inventory.map(({ path, type, sizeBytes, analysisStatus }) => ({ path, type, sizeBytes, analysisStatus })),
    findings: r.findings.map(projectFinding), limitations: r.limitations }
  }
  const facts = source.type === 'website' ? {
    reachable: source.result.reachable, httpStatusCode: source.result.httpStatusCode,
    responseTimeMs: source.result.responseTimeMs, httpsEnabled: source.result.httpsEnabled,
  } : undefined
  return { ...common, facts, coverage: { complete: null, percentage: null }, readiness: null,
    modules: [], inventory: [], findings: source.result.findings.map(summary),
    limitations: ['Standalone checks do not measure whole-project coverage or establish production readiness.'] }
}

export function reportBlob(source: ReportSource) {
  const blob = new Blob([JSON.stringify(makeReport(source), null, 2)], { type: 'application/json' })
  if (blob.size > MAX_REPORT_BYTES) throw new Error('The report exceeds the 4 MiB export limit.')
  return blob
}
