import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'
import { analyzeDockerfile } from './api/dockerfileAnalysis'
import { ApiError } from './api/http'
import { analyzeProjectFiles, analyzeProjectZip } from './api/projectAnalysis'
import { checkWebsite } from './api/websiteCheck'
import CheckResult from './components/CheckResult'
import DockerfileCheckForm from './components/DockerfileCheckForm'
import DockerfileResult from './components/DockerfileResult'
import Overview from './components/Overview'
import ProjectAnalysisResult from './components/ProjectAnalysisResult'
import ProjectUploadForm from './components/ProjectUploadForm'
import ProjectZipForm from './components/ProjectZipForm'
import ReportDownload from './components/ReportDownload'
import UrlCheckForm from './components/UrlCheckForm'
import { Card, Icon, PageHeader, WorkflowState, type IconName } from './components/ui'
import { WORKSPACES, type WorkspaceId } from './catalog'
import type { DockerfileAnalysisResponse } from './types/dockerfileAnalysis'
import type { ProjectAnalysisResponse, ProjectUpload } from './types/projectAnalysis'
import type { WebsiteCheckResponse } from './types/websiteCheck'
import type { ReportSource, ResultSnapshot } from './utils/reportExport'
import { initialTheme, saveTheme } from './utils/theme'

type CheckMode = Exclude<WorkspaceId, 'overview'>
type AnalysisError = { message: string; status?: number }

function describeError(error: unknown, fallback: string): AnalysisError {
  return error instanceof ApiError ? { message: error.message, status: error.status } : { message: fallback }
}

function AnalysisState({ loading, error, failureTitle, icon, children }: {
  loading?: string; error: AnalysisError | null; failureTitle: string; icon: IconName; children: ReactNode
}) {
  if (loading) return <WorkflowState kind="loading" title={loading}>Waiting for the analysis response.</WorkflowState>
  if (!error) return <WorkflowState kind="empty" title="No result yet" icon={icon}>{children}</WorkflowState>
  const guidance = error.status === 503 ? 'The service may be at capacity. Wait briefly, then retry.'
    : error.status === 0 ? 'Reconnect and submit the same input again.'
    : error.status === 408 || error.status === 504 || /timed?\s*out|timeout/i.test(error.message) ? 'Try again once the service or upstream site responds.'
    : error.status !== undefined && error.status >= 400 && error.status < 500 ? 'Review the input and submit it again.'
    : 'Try again. If the problem persists, check service availability.'
  return <WorkflowState kind="error" title={failureTitle}><p>{error.message}</p><p>{guidance}</p></WorkflowState>
}

function ResultWorkspace({ source, backTo, children }: { source: ReportSource; backTo: string; children: ReactNode }) {
  const region = useRef<HTMLElement>(null)
  useEffect(() => {
    if (region.current?.getClientRects().length) region.current.focus()
  }, [])
  return <section ref={region} className="workspace-result" aria-label="Latest analysis result" tabIndex={-1}>
    <div className="result-toolbar">
      <p><Icon name="check" /> Result available</p>
      <div className="toolbar-actions">
        <button type="button" className="button button-quiet" onClick={() => document.getElementById(backTo)?.focus()}><Icon name="back" /> Back to input</button>
        <ReportDownload source={source} />
      </div>
    </div>
    {children}
  </section>
}

function App() {
  const [activeCheck, setActiveCheck] = useState<WorkspaceId>('overview')
  const [theme, setTheme] = useState(initialTheme)
  const [projectMode, setProjectMode] = useState<'files' | 'zip'>('files')
  const focusHeading = useRef(false)
  const pending = useRef(new Set<CheckMode>())
  const [websiteResult, setWebsiteResult] = useState<ResultSnapshot<WebsiteCheckResponse> | null>(null)
  const [websiteError, setWebsiteError] = useState<AnalysisError | null>(null)
  const [websiteLoading, setWebsiteLoading] = useState(false)
  const [dockerfileResult, setDockerfileResult] = useState<ResultSnapshot<DockerfileAnalysisResponse> | null>(null)
  const [dockerfileError, setDockerfileError] = useState<AnalysisError | null>(null)
  const [dockerfileLoading, setDockerfileLoading] = useState(false)
  const [projectResult, setProjectResult] = useState<ResultSnapshot<ProjectAnalysisResponse> | null>(null)
  const [projectError, setProjectError] = useState<AnalysisError | null>(null)
  const [projectLoading, setProjectLoading] = useState<'files' | 'zip' | null>(null)
  const activeIndex = WORKSPACES.findIndex(({ id }) => id === activeCheck)
  const activeTab = WORKSPACES[activeIndex]

  useLayoutEffect(() => { document.documentElement.dataset.theme = theme }, [theme])
  useEffect(() => {
    if (focusHeading.current) document.querySelector<HTMLElement>(`#${activeCheck}-panel h1`)?.focus({ preventScroll: true })
    focusHeading.current = false
    window.scrollTo(0, 0)
  }, [activeCheck])

  function openWorkspace(id: WorkspaceId) {
    if (id === activeCheck) {
      document.querySelector<HTMLElement>(`#${id}-panel h1`)?.focus()
      return
    }
    focusHeading.current = true
    setActiveCheck(id)
  }

  function toggleTheme() {
    const next = theme === 'light' ? 'dark' : 'light'
    setTheme(next)
    saveTheme(next)
  }

  function startRequest(mode: CheckMode) {
    if (pending.current.has(mode)) return false
    pending.current.add(mode)
    return true
  }

  function clearWebsiteResult() {
    setWebsiteError(null)
    setWebsiteResult(null)
  }

  async function handleWebsiteSubmit(url: string) {
    if (!startRequest('website')) return
    setWebsiteLoading(true)
    clearWebsiteResult()

    try {
      const response = await checkWebsite(url)
      setWebsiteResult({ result: response, analyzedAt: new Date().toISOString() })
    } catch (err) {
      setWebsiteError(describeError(err, 'An unexpected error occurred while checking the website.'))
    } finally {
      pending.current.delete('website')
      setWebsiteLoading(false)
    }
  }

  function clearDockerfileResult() {
    setDockerfileError(null)
    setDockerfileResult(null)
  }

  async function handleDockerfileSubmit(content: string) {
    if (!startRequest('dockerfile')) return
    setDockerfileLoading(true)
    clearDockerfileResult()

    try {
      const response = await analyzeDockerfile(content)
      setDockerfileResult({ result: response, analyzedAt: new Date().toISOString() })
    } catch (err) {
      setDockerfileError(describeError(err, 'An unexpected error occurred while analyzing the Dockerfile.'))
    } finally {
      pending.current.delete('dockerfile')
      setDockerfileLoading(false)
    }
  }

  function clearProjectResult() {
    setProjectError(null)
    setProjectResult(null)
  }

  async function handleProjectSubmit(mode: 'files' | 'zip', analyze: () => Promise<ProjectAnalysisResponse>) {
    if (!startRequest('project')) return
    setProjectLoading(mode)
    clearProjectResult()

    try {
      const response = await analyze()
      setProjectResult({ result: response, analyzedAt: new Date().toISOString() })
    } catch (err) {
      setProjectError(describeError(err, 'Could not analyze the project files.'))
    } finally {
      pending.current.delete('project')
      setProjectLoading(null)
    }
  }

  function handleTabKeyDown(event: KeyboardEvent<HTMLButtonElement>) {
    const lastIndex = WORKSPACES.length - 1
    let nextIndex: number
    switch (event.key) {
      case 'ArrowUp': case 'ArrowLeft': nextIndex = activeIndex === 0 ? lastIndex : activeIndex - 1; break
      case 'ArrowDown': case 'ArrowRight': nextIndex = activeIndex === lastIndex ? 0 : activeIndex + 1; break
      case 'Home': nextIndex = 0; break
      case 'End': nextIndex = lastIndex; break
      default: return
    }
    event.preventDefault()
    const nextCheck = WORKSPACES[nextIndex].id
    setActiveCheck(nextCheck)
    document.getElementById(`${nextCheck}-tab`)?.focus()
  }

  return (
    <div className="app-shell">
      <a className="skip-link" href="#workspace-main">Skip to workspace</a>
      <aside className="sidebar">
        <button type="button" className="brand" aria-label="ShipShape home" onClick={() => openWorkspace('overview')}>
          <img src="/favicon.svg" alt="" width="38" height="38" />
          <span><strong>ShipShape</strong><small>Readiness workspace</small></span>
        </button>
        <p className="nav-caption">Workspace</p>
        <div className="check-tabs" role="tablist" aria-label="Readiness check type" aria-orientation="vertical">
          {WORKSPACES.map(({ id, label, icon }) => (
            <button
              key={id}
              type="button"
              role="tab"
              id={`${id}-tab`}
              className="check-tab"
              aria-selected={activeCheck === id}
              aria-controls={`${id}-panel`}
              tabIndex={activeCheck === id ? 0 : -1}
              onClick={() => setActiveCheck(id)}
              onKeyDown={handleTabKeyDown}
            >
              <Icon name={icon} /><span>{label}</span>
            </button>
          ))}
        </div>
        <div className="sidebar-note"><Icon name="shield" /><span>Pre-deployment checks</span></div>
      </aside>

      <div className="app-stage">
        <header className="workspace-bar">
          <div className="breadcrumb"><span>Workspace</span><span aria-hidden="true">/</span><strong>{activeTab.label}</strong></div>
          <button type="button" className="button button-quiet theme-toggle" aria-label="Dark mode" aria-pressed={theme === 'dark'} onClick={toggleTheme}>
            <Icon name={theme === 'dark' ? 'moon' : 'sun'} /><span aria-hidden="true">{theme === 'dark' ? 'Dark' : 'Light'}</span>
          </button>
        </header>

        <main className="app-main" id="workspace-main" tabIndex={-1}>
          <div role="tabpanel" id="overview-panel" aria-labelledby="overview-tab" hidden={activeCheck !== 'overview'}><Overview open={openWorkspace} /></div>
          <div className="workspace-panel" role="tabpanel" id="website-panel" aria-labelledby="website-tab" hidden={activeCheck !== 'website'}>
            <PageHeader {...WORKSPACES[1]} title="Website Check" />
            <Card title="Website target" intro="Use a publicly reachable HTTP or HTTPS URL.">
              <UrlCheckForm onSubmit={handleWebsiteSubmit} onEdit={clearWebsiteResult} loading={websiteLoading} />
            </Card>
            {websiteResult ? <ResultWorkspace source={{ type: 'website', ...websiteResult }} backTo="website-url"><CheckResult result={websiteResult.result} /></ResultWorkspace>
              : <AnalysisState error={websiteError} failureTitle="Check failed" icon="globe" loading={websiteLoading ? 'Checking website…' : undefined}>A completed check shows the actual response, header findings and suggestions here.</AnalysisState>}
          </div>
          <div className="workspace-panel" role="tabpanel" id="dockerfile-panel" aria-labelledby="dockerfile-tab" hidden={activeCheck !== 'dockerfile'}>
            <PageHeader {...WORKSPACES[2]} title="Dockerfile Analysis" />
            <Card title="Dockerfile workspace" intro="Paste the Dockerfile you want to check. Instructions are reviewed as text.">
              <DockerfileCheckForm onSubmit={handleDockerfileSubmit} onEdit={clearDockerfileResult} loading={dockerfileLoading} />
            </Card>
            {dockerfileResult ? <ResultWorkspace source={{ type: 'dockerfile', ...dockerfileResult }} backTo="dockerfile-content"><DockerfileResult result={dockerfileResult.result} /></ResultWorkspace>
              : <AnalysisState error={dockerfileError} failureTitle="Analysis failed" icon="terminal" loading={dockerfileLoading ? 'Analyzing Dockerfile…' : undefined}>Run a check to see the rule outcomes and suggested corrections.</AnalysisState>}
          </div>
          <div className="workspace-panel" role="tabpanel" id="project-panel" aria-labelledby="project-tab" hidden={activeCheck !== 'project'}>
            <PageHeader {...WORKSPACES[3]} title="Project Analysis" />
            <Card title="Project input" intro="Add individual files with project-relative paths, or upload one ZIP archive.">
              <div className="input-switch" id="project-input" role="group" aria-label="Project upload method" tabIndex={-1}>
                <button type="button" className="button" aria-pressed={projectMode === 'files'} aria-controls="project-file-mode" onClick={() => setProjectMode('files')}><Icon name="files" /> Selected files</button>
                <button type="button" className="button" aria-pressed={projectMode === 'zip'} aria-controls="project-zip-mode" onClick={() => setProjectMode('zip')}><Icon name="package" /> Upload a ZIP instead</button>
              </div>
              <div id="project-file-mode" hidden={projectMode !== 'files'}>
                <ProjectUploadForm onSubmit={(files: ProjectUpload[], name) => handleProjectSubmit('files', () => analyzeProjectFiles(files, name))} onEdit={clearProjectResult} loading={projectLoading !== null} />
              </div>
              <div id="project-zip-mode" hidden={projectMode !== 'zip'}>
                <ProjectZipForm onSubmit={(file, name) => void handleProjectSubmit('zip', () => analyzeProjectZip(file, name))} onEdit={clearProjectResult} loading={projectLoading !== null} />
              </div>
            </Card>
            {projectResult ? <ResultWorkspace source={{ type: 'project', ...projectResult }} backTo="project-input"><ProjectAnalysisResult result={projectResult.result} /></ResultWorkspace>
              : <AnalysisState error={projectError} failureTitle="Project analysis failed" icon="files" loading={projectLoading === 'zip' ? 'Analyzing ZIP archive…' : projectLoading === 'files' ? 'Analyzing selected project files…' : undefined}>The report shows static findings, the readiness score and how much of the project was covered.</AnalysisState>}
          </div>
        </main>
        <footer className="app-footer"><span>ShipShape</span><span>Static findings support release decisions. They do not establish production readiness.</span></footer>
      </div>
    </div>
  )
}

export default App
