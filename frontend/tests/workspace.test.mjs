import test from 'node:test'
import assert from 'node:assert/strict'
import { validateFiles, projectName } from '../src/utils/projectIntake.ts'
import { resolveTheme, saveTheme, initialTheme, THEME_KEY } from '../src/utils/theme.ts'

const file = (path, bytes = 1) => ({ path, file: new File([new Uint8Array(bytes)], 'fixture.txt') })

test('file admission keeps individual multipart uploads at the exact server byte boundary', () => {
  const chosen = file(' ./config\\app.env ', 512_000)
  assert.deepEqual(validateFiles([chosen], ' demo '), { uploads: [{ path: 'config/app.env', file: chosen.file }], name: 'demo' })
  assert.match(validateFiles([file('fixture.txt', 512_001)], '').error, /512,000-byte/)
})

test('file admission bounds combined selection even when each entry is allowed', () => {
  assert.match(validateFiles([], '').error, /between 1 and 200/)
  const many = Array.from({ length: 200 }, (_, i) => file(`${i}.txt`))
  assert.equal(validateFiles(many, '').uploads.length, 200)
  assert.match(validateFiles([...many, file('extra.txt')], '').error, /200/)
  const total = Array.from({ length: 10 }, (_, i) => file(`${i}.txt`, 500_000))
  assert.equal(validateFiles(total, '').uploads.length, 10)
  assert.match(validateFiles([...total, file('extra.txt')], '').error, /5,000,000/)
})

test('normalization rejects collisions and unsafe relative path segments before submission', () => {
  assert.match(validateFiles([file('docs/a%22b'), file('./docs\\a"b')], '').error, /duplicates/)
  for (const path of ['dir//name', '../name', '/absolute', 'C:\\name', 'a/./b', 'a\u0000b', `a/${'x'.repeat(256)}`]) {
    assert.match(validateFiles([file(path)], '').error, /relative path/, path)
  }
  assert.equal(validateFiles([file('./ name')], '').uploads[0].path, './ name')
})

test('optional project names retain Java whitespace behavior and enforce the length bound', () => {
  assert.equal(projectName('\u2000'), '')
  assert.equal(projectName('\u00a0'), '\u00a0')
  assert.equal(projectName('x'.repeat(120)).length, 120)
  assert.equal(projectName('x'.repeat(121)), null)
  assert.equal(projectName('x\ty'), null)
})

test('theme preference overrides system appearance and tolerates blocked storage', (t) => {
  const values = new Map()
  const savedStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  const savedWindow = Object.getOwnPropertyDescriptor(globalThis, 'window')
  t.after(() => {
    if (savedStorage) Object.defineProperty(globalThis, 'localStorage', savedStorage); else delete globalThis.localStorage
    if (savedWindow) Object.defineProperty(globalThis, 'window', savedWindow); else delete globalThis.window
  })
  Object.defineProperty(globalThis, 'window', { configurable: true, value: { matchMedia: () => ({ matches: true }) } })
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value) } })
  assert.equal(resolveTheme('unrecognized', false), 'light')
  assert.equal(initialTheme(), 'dark')
  saveTheme('light')
  assert.deepEqual([...values], [[THEME_KEY, 'light']])
  assert.equal(initialTheme(), 'light')
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, get() { throw new Error('blocked') } })
  assert.doesNotThrow(() => saveTheme('light'))
  assert.equal(initialTheme(), 'dark')
})
