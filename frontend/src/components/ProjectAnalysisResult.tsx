import type { ProjectAnalysisResponse, ProjectStatus } from '../types/projectAnalysis'
import type { StatusTone } from '../utils/status'

const STATUS_TONE: Record<ProjectStatus, StatusTone> = {
  PASS: 'success',
  WARNING: 'warning',
  FAIL: 'failure',
  NOT_CHECKED: 'neutral',
  NOT_APPLICABLE: 'neutral',
  ERROR: 'failure',
}

function StatusBadge({ status }: { status: ProjectStatus }) {
  return <span className={`badge badge-${STATUS_TONE[status]}`}>{status}</span>
}

function displayModules(names: string[]) {
  return names.length > 0 ? names.join(', ') : 'None'
}

function ProjectAnalysisResult({ result }: { result: ProjectAnalysisResponse }) {
  const { overallStatus, coverageComplete } = result
  const tone = overallStatus === 'PASS' && !coverageComplete ? 'neutral' : STATUS_TONE[overallStatus]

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
        <div aria-label="Overall analysis status"><StatusBadge status={overallStatus} /></div>
      </header>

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
                <span className="header-value">{findingCount} {findingCount === 1 ? 'finding' : 'findings'}</span>
              </div>
              <StatusBadge status={status} />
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
        {result.findings.length === 0 && <p className="result-empty">No findings were returned.</p>}
        <ul className="finding-list" aria-label="Project findings">
          {result.findings.map((finding, index) => (
            <li className="finding-item" key={`${finding.ruleId}-${index}`}>
              <div className="finding-heading">
                <h4>{finding.name}</h4>
                <StatusBadge status={finding.status} />
              </div>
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
            </li>
          ))}
        </ul>
      </section>

      <section className="result-section" aria-labelledby="project-limitations-heading">
        <div className="result-section-heading"><h3 id="project-limitations-heading">Limitations</h3></div>
        <ul>{result.limitations.map((item, index) => <li key={index}>{item}</li>)}</ul>
      </section>
    </section>
  )
}

export default ProjectAnalysisResult
