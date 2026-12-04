import { useRef, useState, type KeyboardEvent } from 'react'
import { analyzeDockerfile } from './api/dockerfileAnalysis'
import { ApiError } from './api/http'
import { analyzeProjectFiles, analyzeProjectZip } from './api/projectAnalysis'
import { checkWebsite } from './api/websiteCheck'
import CheckResult from './components/CheckResult'
import DockerfileCheckForm from './components/DockerfileCheckForm'
import DockerfileResult from './components/DockerfileResult'
import ProjectAnalysisResult from './components/ProjectAnalysisResult'
import ProjectUploadForm from './components/ProjectUploadForm'
import ProjectZipForm from './components/ProjectZipForm'
import ReportDownload from './components/ReportDownload'
import UrlCheckForm from './components/UrlCheckForm'
import type { DockerfileAnalysisResponse } from './types/dockerfileAnalysis'
import type { ProjectAnalysisResponse, ProjectUpload } from './types/projectAnalysis'
import type { WebsiteCheckResponse } from './types/websiteCheck'
import type { ResultSnapshot } from './utils/reportExport'

const CHECKS = [
  {
    id: 'website', label: 'Website Check', heading: 'Check a website before deployment',
    intro: 'Submit a public URL to verify that it is reachable and review its HTTP and security readiness.',
  },
  {
    id: 'dockerfile', label: 'Dockerfile Analysis', heading: 'Analyze a Dockerfile before deployment',
    intro: 'Paste Dockerfile contents to run rule-based static checks. The file is analyzed as text and is never executed.',
  },
  {
    id: 'project', label: 'Project Analysis', heading: 'Analyze project files before deployment',
    intro: 'Upload selected files to review static findings and see which checks were covered.',
  },
] as const

type CheckMode = (typeof CHECKS)[number]['id']

function App() {
  const [activeCheck, setActiveCheck] = useState<CheckMode>('website')
  const pending = useRef(new Set<CheckMode>())
  const [websiteResult, setWebsiteResult] = useState<ResultSnapshot<WebsiteCheckResponse> | null>(null)
  const [websiteError, setWebsiteError] = useState<string | null>(null)
  const [websiteLoading, setWebsiteLoading] = useState(false)
  const [dockerfileResult, setDockerfileResult] = useState<ResultSnapshot<DockerfileAnalysisResponse> | null>(null)
  const [dockerfileError, setDockerfileError] = useState<string | null>(null)
  const [dockerfileLoading, setDockerfileLoading] = useState(false)
  const [projectResult, setProjectResult] = useState<ResultSnapshot<ProjectAnalysisResponse> | null>(null)
  const [projectError, setProjectError] = useState<string | null>(null)
  const [projectLoading, setProjectLoading] = useState<'files' | 'zip' | null>(null)
  const activeIndex = CHECKS.findIndex(({ id }) => id === activeCheck)
  const activeTab = CHECKS[activeIndex]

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
      setWebsiteError(
        err instanceof ApiError
          ? err.message
          : 'An unexpected error occurred while checking the website.',
      )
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
      setDockerfileError(
        err instanceof ApiError
          ? err.message
          : 'An unexpected error occurred while analyzing the Dockerfile.',
      )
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
      setProjectError(err instanceof ApiError ? err.message : 'Could not analyze the project files.')
    } finally {
      pending.current.delete('project')
      setProjectLoading(null)
    }
  }

  function handleTabKeyDown(event: KeyboardEvent<HTMLButtonElement>) {
    const lastIndex = CHECKS.length - 1
    let nextIndex: number
    switch (event.key) {
      case 'ArrowLeft': nextIndex = activeIndex === 0 ? lastIndex : activeIndex - 1; break
      case 'ArrowRight': nextIndex = activeIndex === lastIndex ? 0 : activeIndex + 1; break
      case 'Home': nextIndex = 0; break
      case 'End': nextIndex = lastIndex; break
      default: return
    }
    event.preventDefault()
    const nextCheck = CHECKS[nextIndex].id
    setActiveCheck(nextCheck)
    document.getElementById(`${nextCheck}-tab`)?.focus()
  }

  return (
    <div className="app-shell">
      <header className="app-header">
        <div className="brand">
          <span className="brand-mark" aria-hidden="true">
            SS
          </span>
          <div>
            <h1>ShipShape</h1>
            <p>Pre-Deployment Readiness Checker</p>
          </div>
        </div>
      </header>

      <main className="app-main">
        <section className="intro">
          <h2>{activeTab.heading}</h2>
          <p>{activeTab.intro}</p>
        </section>

        <nav className="check-tabs" role="tablist" aria-label="Readiness check type">
          {CHECKS.map(({ id, label }) => (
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
              {label}
            </button>
          ))}
        </nav>

        <div role="tabpanel" id="website-panel" aria-labelledby="website-tab" hidden={activeCheck !== 'website'}>
          <UrlCheckForm onSubmit={handleWebsiteSubmit} onEdit={clearWebsiteResult} loading={websiteLoading} />
          {websiteLoading && <p className="field-hint" role="status">Checking website…</p>}

          {websiteError && (
            <div className="alert alert-error" role="alert">
              <strong>Check failed</strong>
              <span>{websiteError}</span>
            </div>
          )}

          {websiteResult && <><ReportDownload source={{ type: 'website', ...websiteResult }} /><CheckResult result={websiteResult.result} /></>}
        </div>
        <div role="tabpanel" id="dockerfile-panel" aria-labelledby="dockerfile-tab" hidden={activeCheck !== 'dockerfile'}>
          <DockerfileCheckForm
            onSubmit={handleDockerfileSubmit}
            onEdit={clearDockerfileResult}
            loading={dockerfileLoading}
          />
          {dockerfileLoading && <p className="field-hint" role="status">Analyzing Dockerfile…</p>}

          {dockerfileError && (
            <div className="alert alert-error" role="alert">
              <strong>Analysis failed</strong>
              <span>{dockerfileError}</span>
            </div>
          )}

          {dockerfileResult && <><ReportDownload source={{ type: 'dockerfile', ...dockerfileResult }} /><DockerfileResult result={dockerfileResult.result} /></>}
        </div>
        <div role="tabpanel" id="project-panel" aria-labelledby="project-tab" hidden={activeCheck !== 'project'}>
          <ProjectUploadForm onSubmit={(files: ProjectUpload[], name) => handleProjectSubmit('files', () => analyzeProjectFiles(files, name))}
            onEdit={clearProjectResult} loading={projectLoading !== null} />
          <ProjectZipForm onSubmit={(file, name) => void handleProjectSubmit('zip', () => analyzeProjectZip(file, name))}
            onEdit={clearProjectResult} loading={projectLoading !== null} />
          {projectLoading && <p className="field-hint" role="status">
            {projectLoading === 'zip' ? 'Analyzing ZIP archive…' : 'Analyzing selected project files…'}
          </p>}
          {projectError && (
            <div className="alert alert-error" role="alert">
              <strong>Project analysis failed</strong>
              <span>{projectError}</span>
            </div>
          )}
          {projectResult && <><ReportDownload source={{ type: 'project', ...projectResult }} /><ProjectAnalysisResult result={projectResult.result} /></>}
        </div>
      </main>

      <footer className="app-footer">
        <span>ShipShape - Pre-Deployment Readiness Checker</span>
      </footer>
    </div>
  )
}

export default App
