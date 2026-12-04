import { useMemo, useState } from 'react'
import { PROJECT_STATUSES, type ProjectAnalysisResponse, type ProjectStatus } from '../types/projectAnalysis'
import type { StatusTone } from '../utils/status'
import { scoreReadiness } from '../utils/readinessScore'
import ReadinessSummary from './ReadinessSummary'

const STATUS_TONE: Record<ProjectStatus, StatusTone> = {
  PASS: 'success',
  WARNING: 'warning',
  FAIL: 'failure',
  NOT_CHECKED: 'neutral',
  NOT_APPLICABLE: 'neutral',
  ERROR: 'failure',
}

function StatusBadge({ status, incomplete }: { status: ProjectStatus; incomplete?: boolean }) {
  return <span className={`badge badge-${incomplete && status === 'PASS' ? 'neutral' : STATUS_TONE[status]}`}>{status}</span>
}

function displayModules(names: string[]) {
  return names.length > 0 ? names.join(', ') : 'None'
}

function ProjectAnalysisResult({ result }: { result: ProjectAnalysisResponse }) {
  const { overallStatus, coverageComplete } = result
  const tone = overallStatus === 'PASS' && !coverageComplete ? 'neutral' : STATUS_TONE[overallStatus]
  const score = useMemo(() => scoreReadiness(result), [result])
  const [query, setQuery] = useState('')
  const [statusFilter, setStatusFilter] = useState('')
  const [severityFilter, setSeverityFilter] = useState('')
  const [moduleFilter, setModuleFilter] = useState('')
  const [page, setPage] = useState(0)
  const pageSize = 30
  const { counts, severities, indexed } = useMemo(() => {
    const counts = new Map<string, number>()
    const severities = new Map<string, number>()
    const indexed = result.findings.map((finding, index) => {
      counts.set(finding.status, (counts.get(finding.status) ?? 0) + 1)
      severities.set(finding.severity, (severities.get(finding.severity) ?? 0) + 1)
      const terms = [finding.name, finding.ruleId, finding.category, finding.filePath, finding.serviceIdentifier,
        finding.explanation, finding.recommendation, finding.advisory?.id, finding.advisory?.packageName]
      return { finding, index, text: terms.filter(Boolean).join(' ').toLowerCase() }
    })
    return { counts, severities, indexed }
  }, [result.findings])
  const filtered = useMemo(() => {
    const needle = query.trim().toLowerCase()
    return indexed.filter(({ finding, text }) => (!statusFilter || finding.status === statusFilter)
      && (!severityFilter || finding.severity === severityFilter)
      && (!moduleFilter || finding.category === moduleFilter) && text.includes(needle))
  }, [indexed, query, statusFilter, severityFilter, moduleFilter])
  const first = page * pageSize
  const last = Math.min(first + pageSize, filtered.length)

  return (
    <section className={`result-card project-result result-${tone}`} aria-labelledby="project-result-heading">
      <header className="result-header" aria-live="polite">
        <div>
          <p className="result-eyebrow">Project Analysis</p>
          <h2 id="project-result-heading">{result.projectName}</h2>
          <p className="result-note">
            {coverageComplete ? 'Coverage complete for these checks.' : 'Incomplete analysis coverage.'}{' '}
            Static checks do not confirm production readiness.
          </p>
        </div>
        <div aria-label="Overall analysis status"><StatusBadge status={overallStatus} incomplete={!coverageComplete} /></div>
      </header>

      <ReadinessSummary score={score} />

      <section className="result-section" aria-labelledby="project-coverage-heading">
        <h3 id="project-coverage-heading">Coverage and Modules</h3>
        <dl className="result-grid">
          <div className="result-item result-item-wide">
            <dt>Implemented modules ({result.implementedModules.length})</dt>
            <dd>{displayModules(result.implementedModules)}</dd>
          </div>
          <div className="result-item">
            <dt>Incomplete modules</dt>
            <dd>{displayModules(result.incompleteModules)}</dd>
          </div>
          <div className="result-item">
            <dt>Not checked modules</dt>
            <dd>{displayModules(result.notCheckedModules)}</dd>
          </div>
        </dl>
        <ul className="header-list project-modules" aria-label="Module summaries">
          {result.modules.map(({ module, status, findingCount }) => (
            <li key={module} className="header-row">
              <div className="header-main">
                <span className="header-name">{module}</span>
                <span className="header-value">{findingCount} {findingCount === 1 ? 'finding' : 'findings'}
                  {result.incompleteModules.includes(module) && ' · Incomplete'}</span>
              </div>
              <StatusBadge status={status} incomplete={result.incompleteModules.includes(module)} />
            </li>
          ))}
        </ul>
      </section>

      <section className="result-section" aria-labelledby="project-inventory-heading">
        <div className="result-section-heading">
          <h3 id="project-inventory-heading">File Inventory</h3>
          <span className="result-section-meta">{result.inventory.length} files</span>
        </div>
        <ul className="header-list" aria-label="Uploaded file inventory">
          {result.inventory.map(({ path, type, sizeBytes, analysisStatus }) => (
            <li key={path} className="header-row">
              <div className="header-main">
                <span className="header-name mono">{path}</span>
                <span className="header-value">{type} · {sizeBytes.toLocaleString('en-US')} bytes</span>
              </div>
              <span className="badge badge-neutral">{analysisStatus}</span>
            </li>
          ))}
        </ul>
      </section>

      <section className="result-section" aria-labelledby="project-findings-heading">
        <div className="result-section-heading">
          <h3 id="project-findings-heading">Findings and Recommendations</h3>
          <span className="result-section-meta">{result.findings.length} findings</span>
        </div>
        <div className="finding-totals">
          <dl aria-label="Counts by status">
            {PROJECT_STATUSES.map(status => <div key={status}><dt>{status}</dt><dd>{counts.get(status) ?? 0}</dd></div>)}
          </dl>
          <dl aria-label="Counts by severity">
            {[...severities].map(([severity, count]) => <div key={severity}><dt>{severity}</dt><dd>{count}</dd></div>)}
          </dl>
        </div>
        <div className="finding-filters" role="group" aria-label="Filter findings">
          <div><label htmlFor="finding-search">Search findings</label><input id="finding-search" type="search" value={query} maxLength={160} onChange={event => { setQuery(event.target.value); setPage(0) }} /></div>
          <div><label htmlFor="finding-status">Status</label><select id="finding-status" value={statusFilter} onChange={event => { setStatusFilter(event.target.value); setPage(0) }}>
            <option value="">All statuses</option>{PROJECT_STATUSES.map(status => <option key={status}>{status}</option>)}
          </select></div>
          <div><label htmlFor="finding-severity">Severity</label><select id="finding-severity" value={severityFilter} onChange={event => { setSeverityFilter(event.target.value); setPage(0) }}>
            <option value="">All severities</option>{[...severities.keys()].map(severity => <option key={severity}>{severity}</option>)}
          </select></div>
          <div><label htmlFor="finding-module">Module</label><select id="finding-module" value={moduleFilter} onChange={event => { setModuleFilter(event.target.value); setPage(0) }}>
            <option value="">All modules</option>{result.modules.map(({ module }) => <option key={module}>{module}</option>)}
          </select></div>
        </div>
        <p className="result-section-meta" role="status">
          {filtered.length ? `Showing ${first + 1}–${last} of ${filtered.length} matching findings.` : 'No matching findings.'}
        </p>
        <ul className="finding-list" aria-label="Project findings">
          {filtered.slice(first, last).map(({ finding, index }) => (
            <li className="finding-item" key={`${finding.ruleId}-${index}`}>
              <details>
                <summary><strong>{finding.name}</strong> <StatusBadge status={finding.status} /></summary>
              <div className="header-value">
                {[finding.ruleId, finding.category, finding.severity, finding.serviceIdentifier]
                  .filter(Boolean).join(' · ')}
              </div>
              {finding.filePath && (
                <div className="header-value mono">
                  {finding.filePath}{finding.lineNumber != null ? `:${finding.lineNumber}` : ''}
                </div>
              )}
              {finding.advisory && (
                <p className="header-value">
                  {finding.advisory.ecosystem} {finding.advisory.packageName}@{finding.advisory.version} · direct declaration ·{' '}
                  {finding.advisory.sourceUrl === `https://osv.dev/vulnerability/${finding.advisory.id}`
                    && /^[A-Z][A-Za-z0-9_-]{2,119}$/.test(finding.advisory.id)
                    ? <a href={finding.advisory.sourceUrl} target="_blank" rel="noopener noreferrer">{finding.advisory.id}</a>
                    : finding.advisory.id}
                </p>
              )}
              <p>{finding.explanation}</p>
              <p className="finding-action"><strong>Suggested action:</strong>{' '}
                {finding.recommendation || finding.suggestedAction}
              </p>
              {finding.limitations.length > 0 && (
                <p className="header-value">{finding.limitations.join(' ')}</p>
              )}
              </details>
            </li>
          ))}
        </ul>
        {filtered.length > pageSize && <div className="form-actions finding-pages" role="group" aria-label="Finding pages">
          <button type="button" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
          <button type="button" disabled={last >= filtered.length} onClick={() => setPage(page + 1)}>Next</button>
        </div>}
      </section>

      <section className="result-section" aria-labelledby="project-limitations-heading">
        <div className="result-section-heading"><h3 id="project-limitations-heading">Limitations</h3></div>
        <ul>{result.limitations.map((item, index) => <li key={index}>{item}</li>)}</ul>
      </section>
    </section>
  )
}

export default ProjectAnalysisResult
