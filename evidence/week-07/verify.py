"""Run the Week 7 checks on local servers with synthetic uploads. Requires Playwright and Chrome."""

import json
import os
import re
import signal
import socket
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path
from urllib.request import urlopen

from playwright.sync_api import expect, sync_playwright


OUT = Path(__file__).resolve().parent
ROOT = OUT.parents[1]
FIXTURES = ROOT / 'backend/src/test/resources'
FRONTEND = 'http://localhost:5173'
HEALTH = 'http://localhost:8080/api/health'
UPLOAD = '/api/projects/analyze/files'
MODULES = {'DOCKERFILE', 'COMPOSE', 'SECRETS', 'ENVIRONMENT', 'IGNORE',
           'SPRING_CONFIG', 'DEPENDENCIES', 'HEALTH_RELIABILITY'}
UNCHECKED = {'CI_CD', 'VULNERABILITIES'}
STATUSES = ['PASS', 'WARNING', 'FAIL', 'NOT_CHECKED', 'NOT_APPLICABLE', 'ERROR']
SECRET = 'W07SyntheticOnlyPassword_NotARealCredential94Z'
RAW = 'Week07_Synthetic_Raw_Source_Only'
DEEP_UTF8 = ('深' * 30 + '/') * 15 + '名' * 31 + '.txt'
DEEP_ASCII = ('a' * 29 + '/') * 16 + 'b' * 16 + '.txt'
LINES = []


def record(line):
    print(line, flush=True)
    LINES.append(line)


def command(args, directory='.'):
    result = subprocess.run(args, cwd=ROOT / directory, capture_output=True, text=True)
    if result.returncode != 0:
        raise RuntimeError(f'{" ".join(args)} exited {result.returncode}')
    return result.stdout


def listening(port):
    try:
        with socket.create_connection(('localhost', port), timeout=0.5):
            return True
    except OSError:
        return False


def wait_for(url, process):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline and process.poll() is None:
        try:
            with urlopen(url, timeout=1) as response:
                return response.read()
        except OSError:
            time.sleep(0.25)
    raise RuntimeError(f'Server not ready: {url}')


@contextmanager
def servers():
    ports = (8080, 5173)
    assert not any(map(listening, ports)), 'A verification port is already occupied'
    processes = []
    with tempfile.TemporaryFile() as backend_log, tempfile.TemporaryFile() as frontend_log:
        try:
            for directory, args, log in [
                ('backend', ['mvn', '-B', '-ntp', 'spring-boot:run'], backend_log),
                ('frontend', ['npm', 'run', 'dev'], frontend_log),
            ]:
                processes.append(subprocess.Popen(args, cwd=ROOT / directory, stdout=log,
                                                  stderr=subprocess.STDOUT, start_new_session=True))
            assert json.loads(wait_for(HEALTH, processes[0]))['status'] == 'UP'
            assert b'id="root"' in wait_for(FRONTEND, processes[1])
            assert json.loads(wait_for(FRONTEND + '/api/health', processes[1]))['status'] == 'UP'
            backend_log.seek(0)
            versions = backend_log.read().decode(errors='replace')
            boot = re.search(r'Spring Boot ::\s+\(v([\d.]+)\)', versions)[1]
            tomcat = re.search(r'Apache Tomcat/([\d.]+)', versions)[1]
            record(f'PASS startup: Spring Boot {boot}, Tomcat {tomcat}; backend, frontend, proxied health HTTP 200')
            yield
        finally:
            for process in processes:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
            for process in processes:
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait()
            assert not any(map(listening, ports)), 'A verification port is still listening'
            record('PASS shutdown: no listeners on 8080 or 5173')


def payload(name, content):
    return {'name': name, 'mimeType': 'text/plain', 'buffer': content}


def fixtures(variant):
    risky = variant == 'risky'
    health = FIXTURES / 'health-reliability' / variant
    dependencies = FIXTURES / 'dependency-analysis' / variant
    spring = next(health.glob('application-prod.*'))
    uploads = [
        ('Dockerfile', (health / 'Dockerfile').read_bytes()),
        ('compose.yml', (health / 'compose.yml').read_bytes()),
        (f'services/api/config/profiles/{spring.name}', spring.read_bytes()),
        ('apps/ui/package.json', (dependencies / 'package.json').read_bytes()),
        ('apps/api/pom.xml', (dependencies / 'pom.xml').read_bytes()),
        ('.env', (f'DATABASE_PASSWORD={SECRET}\n' if risky else 'APP_MODE=production\n').encode()),
        ('.gitignore', b'*.log\n' if risky else b'.env\nnode_modules/\ntarget/\n'),
        ('.dockerignore', b'*.log\n' if risky else b'.env\n.git/\nnode_modules/\ntarget/\n'),
        (DEEP_UTF8, RAW.encode()),
        (DEEP_ASCII, b'Synthetic nested file'),
    ]
    if not risky:
        uploads.append(('apps/ui/package-lock.json', (dependencies / 'package-lock.json').read_bytes()))
    return uploads


def project_tab(page):
    page.get_by_role('tab', name='Project Analysis', exact=True).click()
    return page.locator('#project-panel')


def screenshot(page, name, target=None):
    if target:
        locator = page.locator(target) if isinstance(target, str) else target
        locator.evaluate('(item) => item.scrollIntoView({block: "start"})')
    page.screenshot(path=OUT / name, animations='disabled')


def submit(page, panel):
    with page.expect_response(lambda reply: reply.url.endswith(UPLOAD) and reply.request.method == 'POST') as pending:
        panel.get_by_role('button', name='Analyze Project', exact=True).click()
    response = pending.value
    assert response.status == 200, f'Expected multipart HTTP 200, got {response.status}'
    assert 'multipart/form-data; boundary=' in response.request.headers['content-type']
    expect(panel.locator('.project-result')).to_be_visible(timeout=10000)
    return response


def validate_selection(page):
    panel = project_tab(page)
    picker = panel.locator('#project-files')
    button = panel.get_by_role('button', name='Analyze Project', exact=True)
    alert = panel.get_by_role('alert')
    sent = []
    def capture(request):
        if request.url.endswith(UPLOAD):
            sent.append(request.method)
    page.on('request', capture)
    button.click()
    expect(alert).to_contain_text('Select between 1 and 200')
    picker.set_input_files(payload('same.txt', b'one'))
    picker.set_input_files(payload('same.txt', b'two'))
    paths = panel.locator('input[id^="project-path-"]')
    expect(paths).to_have_count(2)
    for unsafe in ('/tmp/file.txt', 'C:\\file.txt', 'dir/../file.txt', 'dir//file.txt',
                   'dir/./file.txt', 'x' * 256, DEEP_ASCII + 'x'):
        paths.nth(0).fill(unsafe)
        button.click()
        expect(alert).to_contain_text('use a relative path')
    for first, second in [('./dir\\same.txt', 'dir/same.txt'), ('dir/a"b.txt', 'dir/a%22b.txt')]:
        paths.nth(0).fill(first)
        paths.nth(1).fill(second)
        button.click()
        expect(alert).to_contain_text('duplicates another uploaded path')
    panel.get_by_role('button', name='Remove file 2', exact=True).click()
    panel.get_by_role('button', name='Remove file 1', exact=True).click()
    picker.set_input_files([payload(f'{index}.txt', b'x') for index in range(201)])
    expect(alert).to_contain_text('at most 200 project files')
    picker.set_input_files(payload('large.txt', b'x' * 512001))
    button.click()
    expect(alert).to_contain_text('512,000-byte limit')
    panel.get_by_role('button', name='Remove file 1', exact=True).click()
    picker.set_input_files([payload(f'{i}.txt', b'x' * size)
                            for i, size in enumerate([512000] * 9 + [392001])])
    button.click()
    expect(alert).to_contain_text('5,000,000 bytes in total')
    screenshot(page, 'upload-validation.png', '#project-selection')
    assert not sent, 'Invalid files should not be submitted'
    page.remove_listener('request', capture)
    record('PASS browser: empty, unsafe, overlong, duplicate, count, per-file, and aggregate validation')


def check_fixture(page, variant):
    page.reload()
    panel = project_tab(page)
    inputs = fixtures(variant)
    panel.locator('#project-files').set_input_files([payload(path.rsplit('/', 1)[-1], data) for path, data in inputs])
    for index, (path, _) in enumerate(inputs):
        panel.locator(f'#project-path-{index}').fill(f'./{path}' if path == DEEP_UTF8 else path)
    panel.locator('#project-name').fill(f'Week 7 {variant} fixture')
    response = submit(page, panel)
    result = response.json()
    statuses = {item['module']: item['status'] for item in result['modules']}
    assert set(result['implementedModules']) == MODULES
    assert UNCHECKED <= set(result['notCheckedModules']) and not result['coverageComplete']
    assert {item['path'] for item in result['inventory']} == {path for path, _ in inputs}
    assert MODULES <= {item['category'] for item in result['findings']
                       if item['status'] not in ('NOT_CHECKED', 'ERROR')}
    assert all(marker not in response.text() for marker in (SECRET, RAW))
    if variant == 'risky':
        assert result['overallStatus'] == statuses['SECRETS'] == statuses['DEPENDENCIES'] == 'FAIL'
        assert statuses['HEALTH_RELIABILITY'] == 'WARNING'
    else:
        assert result['overallStatus'] != 'FAIL' and statuses['SECRETS'] != 'FAIL'
        assert statuses['HEALTH_RELIABILITY'] == statuses['DEPENDENCIES'] == 'PASS'
    card = panel.locator('.project-result')
    visible = card.inner_text()
    assert all(marker not in visible for marker in (SECRET, RAW))
    assert 'Incomplete analysis coverage.' in visible and 'Static checks do not confirm production readiness.' in visible
    assert set(statuses) <= set(card.get_by_role('list', name='Module summaries').locator('.header-name').all_text_contents())
    expect(card.get_by_role('heading', name='Limitations')).to_be_visible()
    expect(card.locator('.finding-action').first).to_contain_text('Suggested action:')
    inventory = card.get_by_role('list', name='Uploaded file inventory')
    expect(inventory).to_contain_text(DEEP_UTF8)
    screenshot(page, f'project-{variant}.png', card)
    if variant == 'risky':
        screenshot(page, 'project-findings.png', card.locator('.finding-item').filter(has_text='SECRETS ·').first)
    if variant == 'corrected':
        page.set_viewport_size({'width': 390, 'height': 844})
        assert page.evaluate('document.documentElement.scrollWidth === window.innerWidth'), 'Mobile overflow'
        screenshot(page, 'nested-inventory.png', inventory.get_by_text(DEEP_UTF8, exact=True))
        page.set_viewport_size({'width': 1440, 'height': 1100})
    record(f'PASS browser: {variant} HTTP 200, {len(inputs)} files, overall {result["overallStatus"]}, '
           f'8 implemented modules, both 500-character paths retained, incomplete coverage and redaction')
    record('  Module statuses: ' + ', '.join(f'{name}={status}' for name, status in sorted(statuses.items())))
    return result


def check_error_and_statuses(page, result):
    page.reload()
    panel = project_tab(page)
    panel.locator('#project-files').set_input_files(payload('readme.txt', b'Synthetic content'))
    url = '**' + UPLOAD
    pending = []
    page.route(url, lambda route: pending.append(route), times=1)
    panel.get_by_role('button', name='Analyze Project', exact=True).click()
    expect(panel.get_by_role('button', name='Analyzing...')).to_be_disabled()
    expect(panel.get_by_role('status')).to_contain_text('Analyzing selected project files')
    assert pending, 'Expected a pending upload'
    pending[0].fulfill(status=400, json={'error': SECRET})
    expect(panel.get_by_role('alert')).to_contain_text('HTTP 400')
    assert SECRET not in panel.inner_text()
    page.route(url, lambda route: route.abort(), times=1)
    panel.get_by_role('button', name='Analyze Project', exact=True).click()
    expect(panel.get_by_role('alert')).to_contain_text('Could not reach the ShipShape backend')
    page.route(url, lambda route: route.fulfill(json={'unexpected': True}), times=1)
    panel.get_by_role('button', name='Analyze Project', exact=True).click()
    expect(panel.get_by_role('alert')).to_contain_text('unexpected project analysis response')
    record('PASS browser: loading state, HTTP error with body withheld, connection failure, invalid response (intercepted)')

    # Exercise all labels and an incomplete PASS without changing the live analyzers' semantics.
    modules = [{'module': f'Fixture {index + 1}', 'status': status, 'findingCount': 1}
               for index, status in enumerate(STATUSES)]
    example = {**result, 'overallStatus': 'PASS', 'coverageComplete': False, 'modules': modules}
    page.route(url, lambda route: route.fulfill(json=example), times=1)
    panel.get_by_role('button', name='Analyze Project', exact=True).click()
    card = panel.locator('.project-result')
    expect(card.get_by_role('list', name='Module summaries').locator('.badge')).to_have_text(STATUSES)
    expect(card).to_contain_text('Incomplete analysis coverage.')
    assert 'result-success' not in card.get_attribute('class')
    record('PASS browser: six distinct statuses and incomplete PASS without a success card (fixture response)')


def check_boundaries(page):
    page.reload()
    panel = project_tab(page)
    panel.locator('#project-files').set_input_files([payload(f'{i}.txt', b'x') for i in range(200)])
    panel.locator('#project-name').fill('200-file limit')
    result = submit(page, panel).json()
    assert len(result['inventory']) == 200 and result['projectName'] == '200-file limit'
    record('PASS multipart: browser UI, 200 files + project name (201 parts) → HTTP 200')

    def request(sizes, name):
        return page.evaluate('''async ({sizes, name}) => {
          const body = new FormData()
          sizes.forEach((size, i) => body.append('files', new Blob(['x'.repeat(size)]), `${i}.txt`))
          if (name) body.append('projectName', 'Boundary fixture')
          const response = await fetch('/api/projects/analyze/files', {method: 'POST', body})
          return [response.status, (await response.json()).error ?? '']
        }''', {'sizes': sizes, 'name': name})

    cases = [
        ('201 files, no name (201 parts)', [1] * 201, False, 400, 'Too many uploaded files'),
        ('201 files + name (202 parts)', [1] * 201, True, 400, 'Request failed'),
        ('one 512,000-byte file', [512000], False, 200, ''),
        ('one 512,001-byte file', [512001], False, 400, 'Uploaded file is too large'),
        ('5,000,000 file bytes total', [512000] * 9 + [392000], False, 200, ''),
        ('5,000,001 file bytes total', [512000] * 9 + [392001], False, 400, 'Uploaded files are too large in total'),
    ]
    for label, sizes, name, status, error in cases:
        observed = request(sizes, name)
        assert observed == [status, error], f'Unexpected response for {label}: HTTP {observed[0]}'
        record(f'PASS multipart: {label} → HTTP {status}' + (f' ({error})' if error else ''))


def check_existing_workflows(page):
    page.get_by_role('tab', name='Website Check').click()
    page.locator('#website-url').fill('https://example.com')
    page.get_by_role('button', name='Check Website').click()
    website = page.locator('#website-panel .result-card')
    expect(website).to_contain_text('HTTPS -> HTTPS', timeout=30000, ignore_case=True)
    expect(website).to_contain_text('Reachability')
    expect(website).to_contain_text('HTTP status code', ignore_case=True)
    screenshot(page, 'website.png', '#website-panel .result-card')
    page.locator('#website-url').fill('http://127.0.0.1:8080/api/health')
    page.get_by_role('button', name='Check Website').click()
    expect(page.locator('#website-panel [role="alert"]')).to_contain_text('Host not allowed')
    record('PASS browser: public Website Check and blocked local URL')

    page.get_by_role('tab', name='Dockerfile Analysis').click()
    page.locator('#dockerfile-content').fill('FROM node:20-alpine\nWORKDIR /app\nCOPY package.json .\n'
                                           'USER node\nHEALTHCHECK CMD true\nCMD ["node", "server.js"]')
    page.get_by_role('button', name='Analyze Dockerfile').click()
    expect(page.locator('#dockerfile-panel .result-card')).to_contain_text('Dockerfile analysis passed')
    screenshot(page, 'dockerfile.png', '#dockerfile-panel .result-card')
    page.locator('#dockerfile-content').fill('')
    page.get_by_role('button', name='Analyze Dockerfile').click()
    expect(page.locator('#dockerfile-error')).to_contain_text('Paste Dockerfile content')
    record('PASS browser: standalone Dockerfile result and empty-input validation')


def main():
    maven = command(['mvn', '-version'])
    java = re.search(r'Java version: (17[\d.]*)\b', maven)
    assert java, 'Set JAVA_HOME to JDK 17'
    maven_version = re.search(r'Apache Maven ([\d.]+)', maven)[1]
    record(f'Java {java[1]}; Maven {maven_version}; '
           f'Node {command(["node", "--version"]).strip()}; npm {command(["npm", "--version"]).strip()}')
    tests = command(['mvn', 'test'], 'backend')
    counts = re.findall(r'Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)', tests)
    total, failures, errors, skipped = map(int, counts[-1])
    assert total > 0 and not (failures or errors or skipped) and 'BUILD SUCCESS' in tests
    record(f'PASS mvn test: {total} tests, {failures} failures, {errors} errors, {skipped} skipped; BUILD SUCCESS')
    command(['npm', 'ci'], 'frontend')
    record('PASS npm ci: exit 0')
    build = command(['npm', 'run', 'build'], 'frontend')
    vite_version = re.search(r'vite v([\d.]+)', build)[1]
    record(f'PASS npm run build: TypeScript and Vite {vite_version} (exit 0)')
    with servers(), sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel='chrome', headless=True)
        record(f'Browser: Chrome {browser.version} (Playwright)')
        page = browser.new_page(viewport={'width': 1440, 'height': 1100})
        page_errors = []
        page.on('pageerror', lambda error: page_errors.append(error.name))
        page.goto(FRONTEND)
        website = page.get_by_role('tab', name='Website Check')
        website.press('ArrowRight')
        expect(page.get_by_role('tab', name='Dockerfile Analysis')).to_be_focused()
        page.keyboard.press('ArrowRight')
        expect(page.get_by_role('tab', name='Project Analysis')).to_be_focused()
        page.keyboard.press('ArrowRight')
        expect(website).to_be_focused()
        record('PASS browser: three-tab keyboard navigation and wrap-around')
        validate_selection(page)
        check_fixture(page, 'risky')
        result = check_fixture(page, 'corrected')
        check_error_and_statuses(page, result)
        check_boundaries(page)
        check_existing_workflows(page)
        assert not page_errors, f'{len(page_errors)} uncaught browser errors'
        browser.close()
        browser_checks = sum(line.startswith('PASS browser:') for line in LINES)
        multipart_checks = sum(line.startswith('PASS multipart:') for line in LINES)
        record(f'Verified: {browser_checks} browser scenarios, {multipart_checks} live multipart boundaries, 0 uncaught browser errors')


if __name__ == '__main__':
    try:
        main()
    finally:
        (OUT / 'verification.txt').write_text('\n'.join(LINES) + '\n', encoding='utf-8')
