import type { ProjectAnalysisResponse, ProjectFinding } from '../types/projectAnalysis'

const WEIGHTS = {
  WARNING: { INFO: 2, LOW: 3, MEDIUM: 8, HIGH: 15, UNSPECIFIED: 5 },
  FAIL: { INFO: 12, LOW: 12, MEDIUM: 20, HIGH: 35, UNSPECIFIED: 20 },
} as const

const known = (status: string) => status === 'PASS' || status === 'WARNING' || status === 'FAIL'

function penalty(finding: ProjectFinding): number {
  if (finding.status !== 'WARNING' && finding.status !== 'FAIL') return 0
  const weights = WEIGHTS[finding.status]
  const severity = finding.severity as keyof typeof weights
  return Object.hasOwn(weights, severity) ? weights[severity] : weights.UNSPECIFIED
}

export function scoreReadiness(result: ProjectAnalysisResponse) {
  const evaluated = new Set<string>()
  const unresolved = new Set(result.incompleteModules)
  const implemented = new Set(result.implementedModules)
  const issues = new Map<string, ProjectFinding>()
  let evidence = false
  for (const finding of result.findings) {
    if (known(finding.status)) {
      evidence = true
      if (finding.category) evaluated.add(finding.category)
    } else if ((finding.status === 'ERROR' || finding.status === 'NOT_CHECKED') && finding.category) {
      unresolved.add(finding.category)
    }
    if (penalty(finding) === 0) continue
    const key = JSON.stringify([finding.category, finding.ruleId ?? finding.name])
    const previous = issues.get(key)
    if (!previous || penalty(finding) > penalty(previous)) issues.set(key, finding)
  }

  const applicable = new Map(result.modules.filter(module => module.status !== 'NOT_APPLICABLE')
    .map(module => [module.module, module.status]))
  const covered = [...applicable].filter(([module, status]) => known(status) && implemented.has(module)
    && evaluated.has(module) && !unresolved.has(module)).length
  const eligible = applicable.size
  const coverage = eligible ? Math.floor(100 * covered / eligible) : null
  const ranked = [...issues.values()].sort((a, b) => penalty(b) - penalty(a))
  const critical = ranked.filter(issue => issue.status === 'FAIL' && issue.severity === 'HIGH')
  const deductions = ranked.reduce((sum, finding) => sum + penalty(finding), 0)
  const score = evidence && eligible > 0 ? Math.max(0, Math.min(critical.length > 0 ? 30 : 100, 100 - deductions)) : null
  const state = score === null ? 'unavailable' : !result.coverageComplete || covered < eligible ? 'provisional' : 'scored'
  const nextActions = ranked.slice(0, 3).map(f => f.recommendation || f.suggestedAction)
  if (state !== 'scored') nextActions.push('Review incomplete modules and supply missing evidence before relying on this result.')
  return { score, state, coverage, covered, eligible, deductions, critical, nextActions } as const
}
