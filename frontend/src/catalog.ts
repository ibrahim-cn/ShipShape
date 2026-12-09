import type { IconName } from './components/ui'

export const WORKSPACES = [
  { id: 'overview', label: 'Overview', icon: 'overview', intro: '' },
  { id: 'website', label: 'Website Check', icon: 'globe', intro: 'Check reachability, HTTPS, response timing and selected security headers for a public URL.' },
  { id: 'dockerfile', label: 'Dockerfile Analysis', icon: 'terminal', intro: 'Review build instructions and runtime defaults with static checks.' },
  { id: 'project', label: 'Project Analysis', icon: 'files', intro: 'Review deployment configuration, readiness findings and coverage from your project files.' },
] as const

export type WorkspaceId = (typeof WORKSPACES)[number]['id']

export const CAPABILITIES: readonly { id: string; name: string; icon: IconName; description: string; workspace: Exclude<WorkspaceId, 'overview'> }[] = [
  { id: 'WEBSITE', name: 'Website Check', icon: 'globe', description: 'HTTP response, reachability, HTTPS and security headers.', workspace: 'website' },
  { id: 'DOCKERFILE', name: 'Dockerfile Analysis', icon: 'terminal', description: 'Base image, runtime user, build instructions and health checks.', workspace: 'dockerfile' },
  { id: 'COMPOSE', name: 'Docker Compose Analysis', icon: 'layers', description: 'Service definitions, published ports and container settings.', workspace: 'project' },
  { id: 'SECRETS', name: 'Secret Detection', icon: 'key', description: 'Potential credential literals, with values withheld.', workspace: 'project' },
  { id: 'ENVIRONMENT', name: 'Environment Analysis', icon: 'sliders', description: 'Dotenv syntax, references and example-file consistency.', workspace: 'project' },
  { id: 'IGNORE', name: 'Ignore File Analysis', icon: 'ignore', description: 'Git and Docker exclusion rules and their effects.', workspace: 'project' },
  { id: 'SPRING_CONFIG', name: 'Spring Boot Configuration Analysis', icon: 'spring', description: 'Production-profile configuration and exposure settings.', workspace: 'project' },
  { id: 'DEPENDENCIES', name: 'Dependency Manifest Analysis', icon: 'package', description: 'Supported Maven and npm manifests, versions and lockfiles.', workspace: 'project' },
  { id: 'HEALTH_RELIABILITY', name: 'Health & Reliability Analysis', icon: 'pulse', description: 'Health checks, startup dependencies, shutdown and limits.', workspace: 'project' },
  { id: 'CI_CD', name: 'CI/CD Pipeline Analysis', icon: 'pipeline', description: 'Static checks on supplied workflow configuration.', workspace: 'project' },
  { id: 'VULNERABILITIES', name: 'Vulnerability Analysis', icon: 'shield', description: 'Opt-in OSV lookups for approved public dependencies.', workspace: 'project' },
]

export function moduleLabel(id: string) {
  return CAPABILITIES.find((item) => item.id === id)?.name ?? id
}

const shortModuleLabels: Readonly<Record<string, string>> = {
  DOCKERFILE: 'Dockerfile', COMPOSE: 'Docker Compose', SECRETS: 'Secrets', ENVIRONMENT: 'Environment',
  IGNORE: 'Ignore files', SPRING_CONFIG: 'Spring config', DEPENDENCIES: 'Dependencies',
  HEALTH_RELIABILITY: 'Health & reliability', CI_CD: 'CI/CD', VULNERABILITIES: 'Vulnerabilities',
}

export function moduleFilterLabel(id: string) {
  return Object.prototype.hasOwnProperty.call(shortModuleLabels, id) ? shortModuleLabels[id] : id
}
