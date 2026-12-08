import { isCheckResult } from './checkResponse.ts'
import { postJson } from './http.ts'
import type { DockerfileAnalysisRequest, DockerfileAnalysisResponse } from '../types/dockerfileAnalysis'

export async function analyzeDockerfile(content: string): Promise<DockerfileAnalysisResponse> {
  const body: DockerfileAnalysisRequest = { content }

  return postJson<DockerfileAnalysisResponse>('/api/checks/dockerfile', body, isCheckResult)
}
