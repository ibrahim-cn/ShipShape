import assert from 'node:assert/strict'
import test from 'node:test'
import { analyzeProjectFiles, analyzeProjectZip } from '../src/api/projectAnalysis.ts'
import { analyzeDockerfile } from '../src/api/dockerfileAnalysis.ts'
import { checkWebsite } from '../src/api/websiteCheck.ts'

test('multipart uses the browser boundary and exposes the typed API error', async (t) => {
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(url, '/api/projects/analyze/files')
    assert.equal(options.headers['Content-Type'], undefined)
    assert.equal(options.body.get('files').name, 'config/app.env')
    assert.equal(options.body.get('projectName'), 'fixture')
    return Response.json({ error: 'Project upload capacity exceeded' }, { status: 503 })
  })
  await assert.rejects(analyzeProjectFiles([{ file: new File(['NAME=fixture'], 'sample'), path: 'config/app.env' }], 'fixture'),
    { name: 'ApiError', status: 503, message: 'Project upload capacity exceeded' })
})

test('a proxy error does not display arbitrary response text', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => new Response('<html>fixture detail</html>', {
    status: 413, headers: { 'Content-Type': 'text/html' },
  }))
  await assert.rejects(analyzeProjectZip(new File(['synthetic'], 'fixture.zip'), ''),
    { name: 'ApiError', status: 413, message: 'Request failed with HTTP 413.' })
})

test('unexpected successful standalone response shapes surface a controlled error', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => Response.json({ overallStatus: 'PASS', findings: [null] }))
  await assert.rejects(analyzeDockerfile('FROM alpine:3.22'), { name: 'ApiError' })
  await assert.rejects(checkWebsite('https://example.invalid'), { name: 'ApiError' })
})

test('malformed successful project JSON and invalid project shapes reject cleanly', async (t) => {
  const replies = [new Response('{', { headers: { 'Content-Type': 'application/json' } }), Response.json({ modules: [] })]
  t.mock.method(globalThis, 'fetch', async () => replies.shift())
  const fixture = new File(['synthetic'], 'fixture.zip')
  await assert.rejects(analyzeProjectZip(fixture, ''), { name: 'ApiError' })
  await assert.rejects(analyzeProjectZip(fixture, ''), { name: 'ApiError' })
})

test('network errors do not tell packaged users to connect directly to an internal port', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => { throw new TypeError('connection unavailable') })
  await assert.rejects(checkWebsite('https://example.invalid'), { name: 'ApiError', status: 0, message: /^(?!.*8080).*ShipShape/ })
})
