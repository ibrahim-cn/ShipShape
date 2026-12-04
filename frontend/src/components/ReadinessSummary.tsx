import type { scoreReadiness } from '../utils/readinessScore'

export default function ReadinessSummary({ score }: { score: ReturnType<typeof scoreReadiness> }) {
  return (
    <section className="result-section" aria-labelledby="readiness-score-heading">
      <div className="result-section-heading"><h3 id="readiness-score-heading">Readiness Score</h3></div>
      <dl className="result-grid">
        <div className="result-item">
          <dt>Static readiness</dt>
          <dd><strong>{score.score === null ? 'Unavailable' : `${score.score}/100${score.state === 'provisional' ? ' · Provisional' : ''}`}</strong></dd>
        </div>
        <div className="result-item">
          <dt>Module coverage</dt>
          <dd>{score.coverage === null ? 'Unavailable' : `${score.coverage}% (${score.covered} of ${score.eligible} applicable modules)`}</dd>
        </div>
      </dl>
      {score.critical.length > 0 && (
        <details><summary>{score.critical.length} critical {score.critical.length === 1 ? 'blocker' : 'blockers'}</summary>
          <ul>{score.critical.map(f => <li key={`${f.category}:${f.ruleId ?? f.name}`}>{f.ruleId ? `${f.ruleId}: ` : ''}{f.name}</li>)}</ul>
        </details>
      )}
      {score.nextActions.length > 0 && <h4>Recommended next actions</h4>}
      {score.nextActions.length > 0 && <ol>{score.nextActions.map((action, index) => <li key={index}>{action}</li>)}</ol>}
      <details>
        <summary>How the score is calculated</summary>
        <p>Starting at 100, the most serious result per module and rule deducts up to 35 points. Passing or repeated findings add no points. High-severity failures cap the score at 30.</p>
        <p>Coverage counts modules with conclusive results and no reported gaps. This static score cannot establish production safety.</p>
      </details>
    </section>
  )
}
