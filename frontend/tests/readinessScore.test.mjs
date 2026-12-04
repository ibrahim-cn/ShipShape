import assert from 'node:assert/strict'
import test from 'node:test'
import { scoreReadiness } from '../src/utils/readinessScore.ts'

const finding = (status, severity = 'INFO', ruleId = 'RULE', category = 'A') =>
  ({ status, severity, ruleId, category, name: ruleId, recommendation: 'Review the finding' })
const report = (findings, modules = [{module: 'A', status: 'PASS'}], incompleteModules = []) =>
  ({ findings, modules, implementedModules: ['A', 'B'], incompleteModules, coverageComplete: !incompleteModules.length })

test('a fully evaluated passing module scores 100; inapplicable modules do not count', () => {
  const result = scoreReadiness(report([finding('PASS')], [{module: 'A', status: 'PASS'}, {module: 'B', status: 'NOT_APPLICABLE'}]))
  assert.deepEqual([result.score, result.state, result.coverage, result.eligible], [100, 'scored', 100, 1])
})

test('unresolved and error findings provide no scoring evidence or coverage', () => {
  for (const status of ['NOT_CHECKED', 'ERROR']) {
    const result = scoreReadiness(report([finding(status)], [{module: 'A', status}], ['A']))
    assert.deepEqual([result.score, result.state, result.coverage], [null, 'unavailable', 0])
  }
})

test('repeated warnings use the strongest penalty once; PASS never offsets it', () => {
  const result = scoreReadiness(report([finding('WARNING', 'LOW'), finding('WARNING', 'HIGH'), finding('PASS')]))
  assert.equal(result.score, 85)
  assert.equal(result.deductions, 15)
})

test('critical failures cap the result even with many passing findings', () => {
  const result = scoreReadiness(report([finding('FAIL', 'HIGH'), ...Array.from({length: 200}, (_, i) => finding('PASS', 'INFO', `PASS-${i}`))]))
  assert.equal(result.score, 30)
  assert.equal(result.critical.length, 1)
})

test('mixed covered and unresolved modules produce separate coverage and a provisional score', () => {
  const result = scoreReadiness(report([finding('PASS'), finding('ERROR', 'HIGH', 'ERROR', 'B')],
    [{module: 'A', status: 'PASS'}, {module: 'B', status: 'ERROR'}, {module: 'C', status: 'NOT_CHECKED'}], ['B', 'C']))
  assert.deepEqual([result.score, result.state, result.coverage], [100, 'provisional', 33])
})

test('known issues can lower the score to zero but never below it', () => {
  assert.equal(scoreReadiness(report(Array.from({length: 4}, (_, i) => finding('FAIL', 'HIGH', `RULE-${i}`)))).score, 0)
})
