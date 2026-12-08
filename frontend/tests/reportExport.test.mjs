import assert from 'node:assert/strict'
import test from 'node:test'
import { makeReport, MAX_REPORT_BYTES, reportBlob } from '../src/utils/reportExport.ts'

const analyzedAt = '2026-01-01T00:00:00.000Z'
const website = { type: 'website', analyzedAt, result: {
  overallStatus: 'PASS', reachable: true, httpStatusCode: 200, httpsEnabled: true, findings: [],
  url: 'https://example.test/?key=private-fixture', securityHeaders: [{ value: 'private-fixture' }],
} }

test('website export keeps public facts and drops URLs, headers and unrelated values', async () => {
  const blob = reportBlob(website)
  assert.equal(blob.type, 'application/json')
  const raw = await blob.text()
  assert.doesNotMatch(raw, /private-fixture/)
  const data = JSON.parse(raw)
  assert.equal(data.analyzedAt, analyzedAt)
  assert.equal(data.facts.httpStatusCode, 200)
  assert.equal(data.coverage.complete, null)
})

test('project export keeps score, inventory and advisory provenance but drops evidence and source', () => {
  const result = { overallStatus: 'WARNING', coverageComplete: false, implementedModules: ['VULNERABILITIES'],
    incompleteModules: ['VULNERABILITIES'], notCheckedModules: [], limitations: ['Static only'],
    modules: [{ module: 'VULNERABILITIES', status: 'WARNING', findingCount: 1 }],
    inventory: [{ path: 'pom.xml', analysisStatus: 'ANALYZED', sizeBytes: 1, content: 'private-fixture' }],
    findings: [{ name: 'Advisory', category: 'VULNERABILITIES', status: 'WARNING', severity: 'HIGH', ruleId: 'VULN-001',
      maskedEvidence: 'private-fixture', advisory: { id: 'TEST-ONE', sourceUrl: 'https://osv.dev/vulnerability/TEST-ONE' } }] }
  const report = makeReport({ type: 'project', analyzedAt, result })
  assert.doesNotMatch(JSON.stringify(report), /private-fixture/)
  assert.equal(report.readiness.state, 'provisional')
  assert.equal(report.coverage.percentage, 0)
  assert.equal(report.inventory[0].path, 'pom.xml')
  assert.equal(report.findings[0].advisory.sourceUrl, 'https://osv.dev/vulnerability/TEST-ONE')
  result.findings[0].advisory.sourceUrl = 'https://example.test/unverified'
  assert.equal(makeReport({ type: 'project', analyzedAt, result }).findings[0].advisory.sourceUrl, undefined)
})

test('oversized UTF-8 reports are rejected', () => {
  assert.throws(() => reportBlob({ ...website, result: { ...website.result,
    findings: [{ name: 'é'.repeat(MAX_REPORT_BYTES / 2) }] } }), /4 MiB/)
})

test('Dockerfile reports export findings but not submitted instructions or evidence', () => {
  const report = makeReport({ type: 'dockerfile', analyzedAt, result: {
    overallStatus: 'WARNING', content: 'private-fixture', findings: [{ name: 'Container User', status: 'WARNING',
      explanation: 'No explicit user.', suggestedAction: 'Set a non-root user.', maskedEvidence: 'private-fixture' }],
  } })
  assert.equal(report.analysisType, 'dockerfile')
  assert.equal(report.overallStatus, 'WARNING')
  assert.equal(report.findings[0].recommendation, 'Set a non-root user.')
  assert.doesNotMatch(JSON.stringify(report), /private-fixture/)
})
