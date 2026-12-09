import type { scoreReadiness } from '../utils/readinessScore'
import { InfoDialog } from './ui'

export default function ReadinessSummary({ score }: { score: ReturnType<typeof scoreReadiness> }) {
  return (
    <section className="result-section" aria-labelledby="readiness-score-heading">
      <div className="result-section-heading"><h3 id="readiness-score-heading">Readiness Score</h3></div>
      <div className="readiness-layout">
        <div className="score-visual" aria-hidden="true">
          <svg viewBox="0 0 96 96" fill="none"><circle className="score-track" cx="48" cy="48" r="41" pathLength="100" />
            {score.score !== null && <circle className="score-fill" cx="48" cy="48" r="41" pathLength="100" transform="rotate(-90 48 48)" strokeDasharray={`${score.score} 100`} />}</svg>
          <strong>{score.score ?? '—'}</strong>
        </div>
        <dl className="readiness-facts">
          <div><dt>Static readiness</dt><dd><strong>{score.score === null ? 'Unavailable' : `${score.score}/100${score.state === 'provisional' ? ' · Provisional' : ''}`}</strong></dd></div>
          <div><dt id="coverage-meter-label">Module coverage</dt><dd>{score.coverage === null ? 'Unavailable' : `${score.coverage}% (${score.covered} of ${score.eligible} applicable modules)`}</dd>
            {score.coverage !== null && <meter aria-labelledby="coverage-meter-label" min={0} max={100} value={score.coverage} />}</div>
        </dl>
      </div>
      {score.critical.length > 0 && (
        <details><summary>{score.critical.length} critical {score.critical.length === 1 ? 'blocker' : 'blockers'}</summary>
          <ul>{score.critical.map(f => <li key={`${f.category}:${f.ruleId ?? f.name}`}>{f.ruleId ? `${f.ruleId}: ` : ''}{f.name}</li>)}</ul>
        </details>
      )}
      {score.nextActions.length > 0 && <h4>Recommended next actions</h4>}
      {score.nextActions.length > 0 && <ol>{score.nextActions.map((action, index) => <li key={index}>{action}</li>)}</ol>}
      <InfoDialog label="How the score is calculated" title="How the score is calculated">
        <p>Starting at 100, the most serious result per module and rule deducts up to 35 points. Passing or repeated findings add no points. High-severity failures cap the score at 30.</p>
        <p>Coverage counts modules with conclusive results and no reported gaps. This static score cannot establish production safety.</p>
      </InfoDialog>
    </section>
  )
}
