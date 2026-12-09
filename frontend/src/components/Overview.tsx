import { CAPABILITIES, WORKSPACES, type WorkspaceId } from '../catalog'
import { Icon } from './ui'

export default function Overview({ open }: { open: (id: WorkspaceId) => void }) {
  return <div className="overview">
    <header className="overview-hero">
      <div className="hero-copy">
        <p className="hero-kicker"><Icon name="shield" /> Pre-deployment readiness</p>
        <h1 tabIndex={-1}>Check before you ship.</h1>
        <p>Review a website, a Dockerfile, or a project before deployment. See what was checked, what needs attention, and where the evidence stops.</p>
        <div className="hero-actions">
          <button type="button" className="button button-on-brand" onClick={() => open('project')}>Analyze a project <Icon name="arrow" /></button>
          <button type="button" className="button button-hero-quiet" onClick={() => open('website')}>Check a website</button>
        </div>
      </div>
      <svg className="hero-illustration" viewBox="0 0 300 220" fill="none" aria-hidden="true">
        <path d="M17 57h266M17 109h266M17 161h266M59 21v178m60-178v178m60-178v178m60-178v178" stroke="#507084" strokeOpacity=".32" />
        <path d="m150 34 89 49-89 49-89-49 89-49Z" fill="#28475b" stroke="#7be6ca" strokeWidth="2" />
        <path d="m61 109 89 49 89-49M61 135l89 49 89-49" stroke="#7be6ca" strokeWidth="2" strokeLinejoin="round" />
        <path d="m127 84 15 9 31-17" stroke="#aef2df" strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
        <circle cx="59" cy="161" r="3" fill="#7be6ca"/><circle cx="239" cy="57" r="3" fill="#7be6ca"/>
      </svg>
    </header>

    <section className="overview-section" aria-labelledby="start-heading">
      <div className="section-heading"><h2 id="start-heading">Start an analysis</h2><p>Choose the input you want to review.</p></div>
      <div className="workflow-grid">
        {WORKSPACES.slice(1).map(({ id, label, intro, icon }) => <button type="button" key={id} className="workflow-link" onClick={() => open(id)}>
          <span className="icon-tile"><Icon name={icon} /></span><strong>{label}</strong><span>{intro}</span><Icon name="arrow" className="workflow-arrow" />
        </button>)}
      </div>
    </section>

    <section className="overview-section" aria-labelledby="capabilities-heading">
      <div className="section-heading"><h2 id="capabilities-heading">Analysis capabilities</h2><p>{CAPABILITIES.length} checks across website, Dockerfile and project workflows. Coverage depends on the inputs and enabled checks.</p></div>
      <ul className="capability-grid">
        {CAPABILITIES.map(({ id, name, description, icon }) => <li key={id}><span className="icon-tile"><Icon name={icon} /></span><div><strong>{name}</strong><p>{description}</p></div></li>)}
      </ul>
    </section>
  </div>
}
