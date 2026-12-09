"""Real browser acceptance against local production Compose; no analysis responses are intercepted.

Run from the repository root with the candidate on 4173 and the verified baseline on 4184.
Use --osv with a separate local backend configured for the approved fixture allowlist.
"""
import argparse
import json
import re
from io import BytesIO
from pathlib import Path
from urllib.request import Request, urlopen
from zipfile import ZipFile, ZIP_DEFLATED

from playwright.sync_api import expect, sync_playwright

FIXTURES = Path('backend/src/test/resources')
MODULES = {'DOCKERFILE', 'COMPOSE', 'SECRETS', 'ENVIRONMENT', 'IGNORE', 'SPRING_CONFIG',
           'DEPENDENCIES', 'HEALTH_RELIABILITY', 'CI_CD', 'VULNERABILITIES'}
SAFE = 'FROM alpine:3.22\nWORKDIR /app\nUSER 10001\nHEALTHCHECK CMD test -f /tmp/ready\nCMD ["example-service"]\n'
SAFE_SITE = 'https://example.com/?check=synthetic-redaction-tag'
WIDTHS = {1440: 1040, 1024: 900, 768: 1000, 390: 844}


def tab(page, name):
    page.get_by_role('tab', name=name, exact=True).click()


def theme(page, mode):
    toggle = page.get_by_role('button', name='Dark mode')
    if (toggle.get_attribute('aria-pressed') == 'true') != (mode == 'dark'):
        toggle.click()
    expect(page.locator('html')).to_have_attribute('data-theme', mode)


def shots(page, evidence, name, target=None):
    for mode in ('light', 'dark'):
        theme(page, mode)
        for width, height in WIDTHS.items():
            page.set_viewport_size({'width': width, 'height': height})
            if target:
                page.locator(target).evaluate('(el) => el.scrollIntoView({block:"start"})')
            else:
                page.evaluate('window.scrollTo(0,0)')
            # Let Chrome finish applying the resized viewport and repainting scrolled content.
            page.evaluate('new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))')
            assert page.evaluate('document.documentElement.scrollWidth <= innerWidth'), (name, mode, width)
            if evidence:
                page.screenshot(path=evidence / 'after' / mode / str(width) / f'{name}.png', animations='disabled')
    page.set_viewport_size({'width': 1440, 'height': 1040})
    theme(page, 'light')


def submit(page, endpoint, name, code=200):
    with page.expect_response(f'**{endpoint}') as pending:
        page.get_by_role('button', name=name, exact=True).click()
    response = pending.value
    assert response.status == code, (endpoint, response.status, response.text())
    return response.json()


def download(page, kind):
    with page.expect_download() as pending:
        page.get_by_role('button', name='Download JSON report', exact=True).click()
    assert pending.value.suggested_filename == f'shipshape-{kind}-report.json'
    text = pending.value.path().read_text()
    result = json.loads(text)
    assert (result['schemaVersion'], result['analysisType']) == (1, kind)
    return result, text


def payload(name, data):
    return {'name': name, 'mimeType': 'application/octet-stream', 'buffer': data}


def fixture_project(version):
    result = []
    for family, root in [('health-reliability', ''), ('secret-detection', 'auth/'), ('environment-analysis', 'env/'),
                         ('ignore-analysis', 'ignore/'), ('spring-config-analysis', 'spring/'), ('dependency-analysis', 'manifest/')]:
        folder = FIXTURES / family / version
        for file in sorted(folder.rglob('*')):
            if file.is_file():
                name = file.relative_to(folder).as_posix().replace('.gitignore.fixture', '.gitignore')
                result.append((root + name, file.read_bytes()))
    result.append(('.github/workflows/pipeline.yml', (FIXTURES / 'pipeline-analysis' / f'{version}.yml').read_bytes()))
    return result


def choose_project(page, files, name):
    button = page.get_by_role('button', name='Selected files', exact=True)
    button.click()
    while page.get_by_role('button', name='Remove file 1', exact=True).count():
        page.get_by_role('button', name='Remove file 1', exact=True).click()
    page.locator('#project-files').set_input_files([payload(Path(path).name, body) for path, body in files])
    for index, (path, _) in enumerate(files):
        page.get_by_role('textbox', name=re.compile('Relative path for')).nth(index).fill(path)
    page.locator('#project-name').fill(name)


def baseline_request(base, endpoint, content=None, files=None, name=None):
    if not base:
        return None
    if files is None:
        body, mime = json.dumps(content).encode(), 'application/json'
    else:
        boundary = 'ShipShapeDevelopmentVerification2026'
        mime = f'multipart/form-data; boundary={boundary}'
        body = b''.join(f'--{boundary}\r\nContent-Disposition: form-data; name="files"; filename="{path}"\r\n'
                        'Content-Type: application/octet-stream\r\n\r\n'.encode() + data + b'\r\n' for path, data in files)
        body += f'--{boundary}\r\nContent-Disposition: form-data; name="projectName"\r\n\r\n{name}\r\n--{boundary}--\r\n'.encode()
    with urlopen(Request(base + endpoint, data=body, headers={'Content-Type': mime, 'Accept': 'application/json'}), timeout=15) as result:
        return json.load(result)


def project_semantics(result):
    return {key: sorted(value, key=lambda item: json.dumps(item, sort_keys=True)) if isinstance(value, list) else value
            for key, value in result.items() if key != 'source'}


def assert_layout_accessibility(page):
    page.keyboard.press('Tab')
    expect(page.get_by_role('link', name='Skip to workspace')).to_be_focused()
    page.keyboard.press('Enter')
    expect(page.get_by_role('main')).to_be_focused()
    page.get_by_role('tab', name='Overview', exact=True).focus()
    page.keyboard.press('End')
    expect(page.get_by_role('tab', name='Project Analysis')).to_be_focused()
    page.keyboard.press('Home')
    expect(page.get_by_role('tab', name='Overview', exact=True)).to_be_focused()
    assert page.get_by_role('tab', name='Overview', exact=True).evaluate('(el) => getComputedStyle(el).outlineStyle') != 'none'


def contrast_evidence(page):
    result = {}
    for mode in ('light', 'dark'):
        theme(page, mode)
        ratios = page.evaluate('''() => {
          const tokens = getComputedStyle(document.documentElement);
          const luma = (token) => {
            const hex = tokens.getPropertyValue(token).trim().slice(1);
            const pairs = hex.length === 3 ? Array.from(hex, digit => digit + digit) : hex.match(/../g);
            const rgb = pairs.map(h => parseInt(h, 16) / 255);
            return rgb.map(x => x <= .04045 ? x / 12.92 : ((x + .055) / 1.055) ** 2.4)
              .reduce((sum, x, i) => sum + x * [.2126, .7152, .0722][i], 0);
          };
          return [['ink', 'surface'], ['muted', 'quiet'], ['muted', 'canvas'], ['on-accent', 'accent'],
            ['success', 'success-bg'], ['warning', 'warning-bg'], ['failure', 'failure-bg'], ['neutral', 'neutral-bg'],
            ['nav-muted', 'nav'], ['nav-ink', 'nav-active']].map(([fg, bg]) => {
              const pair = [luma('--' + fg), luma('--' + bg)].sort((a, b) => a - b);
              return {fg, bg, ratio: (pair[1] + .05) / (pair[0] + .05)};
            });
        }''')
        assert min(pair['ratio'] for pair in ratios) >= 4.5, (mode, ratios)
        result[mode] = round(min(pair['ratio'] for pair in ratios), 2)
    return result


def run(page, base, baseline, evidence):
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('requestfailed', lambda request: errors.append(request.failure) if request.failure not in ('net::ERR_INTERNET_DISCONNECTED', 'net::ERR_ABORTED') else None)
    def on_console(message):
        source = message.location.get('url', '')
        handled = (('a status of 400' in message.text and source.endswith(('/api/checks/website', '/api/projects/analyze/zip')))
                   or ('net::ERR_INTERNET_DISCONNECTED' in message.text and source.endswith('/api/checks/website')))
        if message.type == 'error' and not handled:
            errors.append(message.text)
    page.on('console', on_console)
    page.goto(base)
    assert_layout_accessibility(page)
    expect(page.get_by_role('region', name='Analysis capabilities').get_by_role('listitem')).to_have_count(11)
    theme(page, 'dark'); page.reload()
    expect(page.locator('html')).to_have_attribute('data-theme', 'dark')
    contrast = contrast_evidence(page)
    shots(page, evidence, 'overview')
    page.get_by_role('button', name='Check a website', exact=True).click()
    expect(page.get_by_role('heading', name='Website Check', exact=True)).to_be_focused()
    shots(page, evidence, 'website')

    url = page.get_by_role('textbox', name='Website URL')
    page.get_by_role('button', name='Check Website', exact=True).click()
    expect(page.get_by_role('alert')).to_contain_text('Enter a website URL')
    url.fill('https://invalid host')
    rejected = submit(page, '/api/checks/website', 'Check Website', 400)
    expect(page.get_by_role('alert')).to_contain_text(rejected['error'])
    shots(page, evidence, 'website-invalid', '.state-error')
    url.fill(SAFE_SITE)
    page.context.set_offline(True)
    page.get_by_role('button', name='Check Website', exact=True).click()
    expect(page.get_by_role('alert')).to_contain_text('Could not reach the ShipShape service')
    page.context.set_offline(False)
    shots(page, evidence, 'website-offline', '.state-error')
    network = page.context.new_cdp_session(page)
    network.send('Network.enable')
    network.send('Network.emulateNetworkConditions', {'offline': False, 'latency': 900, 'downloadThroughput': -1, 'uploadThroughput': -1})
    try:
        with page.expect_response('**/api/checks/website') as pending:
            page.get_by_role('button', name='Check Website', exact=True).click()
            expect(page.get_by_role('status').filter(has_text='Checking website')).to_be_visible()
            expect(page.get_by_role('button', name='Checking...')).to_be_disabled()
            if evidence:
                page.screenshot(path=evidence / 'after/light/1440/website-loading.png', animations='disabled')
        assert pending.value.status == 200
        website = pending.value.json()
    finally:
        network.send('Network.emulateNetworkConditions', {'offline': False, 'latency': 0, 'downloadThroughput': -1, 'uploadThroughput': -1})
        network.detach()
    assert website['reachable'] is True and website['httpStatusCode'] == 200 and website['httpsEnabled'] is True
    base_website = baseline_request(baseline, '/api/checks/website', {'url': SAFE_SITE})
    if base_website:
        for key in ('reachable', 'httpStatusCode', 'httpsEnabled', 'submittedUrlScheme', 'finalUrlScheme', 'overallStatus'):
            assert website[key] == base_website[key], key
        assert [(h['headerName'], h['present']) for h in website['securityHeaders']] == [(h['headerName'], h['present']) for h in base_website['securityHeaders']]
    expect(page.get_by_role('heading', name='Security Headers')).to_be_visible()
    _, export = download(page, 'website')
    assert 'synthetic-redaction-tag' not in export
    shots(page, evidence, 'website-results', '#website-panel .workspace-result')
    page.get_by_role('button', name='Back to input').click()
    expect(url).to_be_focused()

    tab(page, 'Dockerfile Analysis')
    shots(page, evidence, 'dockerfile')
    docker = page.get_by_role('textbox', name='Dockerfile content')
    page.get_by_role('button', name='Analyze Dockerfile', exact=True).click()
    expect(page.get_by_role('alert')).to_contain_text('Paste Dockerfile content')
    docker.fill('x' * 100_001)
    page.get_by_role('button', name='Analyze Dockerfile', exact=True).click()
    expect(page.get_by_role('alert')).to_contain_text('100,000 characters or fewer')
    docker_results = {}
    for key, text in [('safe', SAFE), ('risky', (FIXTURES / 'dockerfile-analysis/fixture-b/Dockerfile').read_text())]:
        docker.fill(text)
        result = submit(page, '/api/checks/dockerfile', 'Analyze Dockerfile')
        same = baseline_request(baseline, '/api/checks/dockerfile', {'content': text})
        assert not same or same == result, key
        exported, _ = download(page, 'dockerfile')
        assert exported['overallStatus'] == result['overallStatus'] and len(exported['findings']) == len(result['findings'])
        docker_results[key] = result['overallStatus']
    shots(page, evidence, 'dockerfile-results', '#dockerfile-panel .workspace-result')

    tab(page, 'Project Analysis')
    shots(page, evidence, 'project')
    analyze = page.get_by_role('button', name='Analyze Project', exact=True)
    analyze.click()
    expect(page.get_by_role('alert')).to_contain_text('between 1 and 200')
    drop = page.locator('#project-files-drop')
    large_batch = page.evaluate_handle('''() => { const t = new DataTransfer(); for (let i = 0; i < 201; i++) t.items.add(new File(['x'], `file${i}.txt`)); return t }''')
    drop.dispatch_event('drop', {'dataTransfer': large_batch})
    expect(page.get_by_role('alert')).to_contain_text('at most 200')
    oversized = page.evaluate_handle("() => { const t = new DataTransfer(); t.items.add(new File([new Uint8Array(512001)], 'large.txt')); return t }")
    drop.dispatch_event('drop', {'dataTransfer': oversized})
    analyze.click()
    expect(page.get_by_role('alert')).to_contain_text('512,000-byte limit')
    shots(page, evidence, 'project-invalid', '#project-panel .ui-card')
    page.get_by_role('button', name='Remove file 1', exact=True).click()
    single = page.evaluate_handle("value => { const t = new DataTransfer(); t.items.add(new File([value], 'Dockerfile')); return t }", SAFE)
    drop.dispatch_event('dragover', {'dataTransfer': single})
    expect(drop).to_have_attribute('data-dragging', 'true')
    drop.dispatch_event('drop', {'dataTransfer': single})
    expect(drop).to_have_attribute('data-dragging', 'false')
    expect(page.locator('#project-selection')).to_contain_text('1 selected')
    page.get_by_role('button', name='Upload a ZIP instead').focus()
    page.keyboard.press('Tab')
    expect(page.locator('#project-files')).to_be_focused()
    with page.expect_file_chooser() as picker:
        page.keyboard.press('Space')
    picker.value.set_files(payload('README.md', b'# Project fixture\n'))
    expect(page.locator('#project-selection')).to_contain_text('2 selected')
    shots(page, evidence, 'project-selection', '#project-panel .ui-card')
    page.get_by_role('button', name='Remove file 2', exact=True).click()
    one = submit(page, '/api/projects/analyze/files', 'Analyze Project')
    assert [item['path'] for item in one['inventory']] == ['Dockerfile']

    results = {}
    for shape in ('risky', 'corrected'):
        files = fixture_project(shape)
        name = f'{shape}-release'
        choose_project(page, files, name)
        multipart = submit(page, '/api/projects/analyze/files', 'Analyze Project')
        expect(page.locator('#project-result-heading')).to_have_text(name)
        expect(page.locator('[aria-label="Module summaries"] li')).to_have_count(10)
        assert {module['module'] for module in multipart['modules']} == MODULES
        assert {item['path'] for item in multipart['inventory']} == {path for path, _ in files}
        assert any(finding['ruleId'] == 'VULN.DISABLED' and finding['status'] == 'NOT_CHECKED' for finding in multipart['findings'])
        base_result = baseline_request(baseline, '/api/projects/analyze/files', files=files, name=name)
        assert not base_result or project_semantics(multipart) == project_semantics(base_result), shape
        project_export, export_text = download(page, 'project')
        assert 'maskedEvidence' not in export_text and len(project_export['findings']) == len(multipart['findings'])
        score = project_export['readiness']
        expect(page.get_by_role('region', name='Readiness Score')).to_contain_text(f"{score['score']}/100")
        if score['state'] == 'provisional':
            expect(page.get_by_role('region', name='Readiness Score')).to_contain_text('Provisional')
        dialogs = page.get_by_role('button', name='How the score is calculated')
        dialogs.click()
        expect(page.get_by_role('dialog')).to_be_visible()
        page.keyboard.press('Escape')
        expect(dialogs).to_be_focused()
        results[shape] = {'overall': multipart['overallStatus'], 'modules': multipart['modules'], 'readiness': score,
                          'coverage': project_export['coverage'], 'coverage_display': page.locator('.readiness-facts dd').nth(1).inner_text(),
                          'findings': len(multipart['findings'])}
    shots(page, evidence, 'project-results', '#project-panel .workspace-result')
    shots(page, evidence, 'project-modules', '#project-coverage-heading')
    shots(page, evidence, 'project-inventory', '#project-inventory-heading')
    status = page.get_by_role('status').filter(has_text='matching findings')
    expect(status).to_contain_text('Showing 1–30')
    page.get_by_role('button', name='Next', exact=True).click()
    expect(status).to_contain_text('Showing 31')
    page.get_by_role('button', name='Previous', exact=True).click()
    expect(status).to_contain_text('Showing 1–30')
    known = next(f for f in multipart['findings'] if f['category'] == 'DOCKERFILE' and f['ruleId'] and f['severity'])
    page.get_by_label('Module', exact=True).select_option(known['category'])
    page.get_by_label('Severity', exact=True).select_option(known['severity'])
    page.get_by_label('Status', exact=True).select_option(known['status'])
    search = page.get_by_role('searchbox', name='Search findings')
    search.fill(known['ruleId'])
    detail = page.get_by_role('table', name='Project findings').locator('summary').first
    detail.focus(); page.keyboard.press('Enter')
    expect(page.get_by_role('table', name='Project findings').get_by_text('Suggested action:', exact=True).first).to_be_visible()
    shots(page, evidence, 'findings-filtered', '#project-findings-heading')
    search.fill('no-matches-in-shipshape-qa')
    expect(page.get_by_text('No matching findings.', exact=True)).to_be_visible()
    page.get_by_role('button', name='Clear filters').click()
    expect(status).to_contain_text('Showing 1–30')

    page.get_by_role('button', name='Upload a ZIP instead', exact=True).click()
    shots(page, evidence, 'zip')
    contents = BytesIO()
    with ZipFile(contents, 'w', ZIP_DEFLATED) as archive:
        for path, data in files:
            archive.writestr(path, data)
    page.locator('#project-zip').set_input_files(payload('oversized.zip', bytes(1_000_001)))
    expect(page.get_by_role('button', name='Analyze ZIP')).to_be_disabled()
    page.get_by_role('button', name='Remove archive').click()
    zipped = page.evaluate_handle("data => { const t = new DataTransfer(); t.items.add(new File([new Uint8Array(data)], 'project.zip', {type:'application/zip'})); return t }", list(contents.getvalue()))
    page.locator('#project-zip-drop').dispatch_event('drop', {'dataTransfer': zipped})
    page.locator('#zip-name').fill('corrected-release')
    archive_report = submit(page, '/api/projects/analyze/zip', 'Analyze ZIP')
    assert archive_report['source'] == 'ZIP_ARCHIVE'
    assert project_semantics(archive_report) == project_semantics(multipart)
    shots(page, evidence, 'zip-results', '#project-panel .workspace-result')
    page.locator('#project-zip').set_input_files(payload('invalid.zip', b'not a ZIP'))
    invalid = submit(page, '/api/projects/analyze/zip', 'Analyze ZIP', 400)
    expect(page.get_by_role('alert')).to_contain_text(invalid['error'])
    tab(page, 'Dockerfile Analysis')
    expect(page.locator('#dockerfile-content')).to_have_value((FIXTURES / 'dockerfile-analysis/fixture-b/Dockerfile').read_text())
    assert not errors, errors
    return {'website': {'status': website['overallStatus'], 'http': website['httpStatusCode'], 'header_count': len(website['securityHeaders'])},
            'dockerfile': docker_results, 'projects': results, 'zip_matches_multipart': True,
            'baseline_api_parity': bool(baseline), 'viewports': list(WIDTHS), 'themes': ['light', 'dark'],
            'minimum_sampled_contrast_ratio': contrast, 'unexpected_browser_errors': errors}


def osv(page, base):
    page.goto(base)
    tab(page, 'Project Analysis')
    results = {}
    for package, version in [('lodash', '4.17.20'), ('express', '5.1.0')]:
        choose_project(page, [('package.json', json.dumps({'name': 'synthetic-advisory-fixture', 'dependencies': {package: version}}).encode())], package)
        result = submit(page, '/api/projects/analyze/files', 'Analyze Project')
        findings = [entry for entry in result['findings'] if entry['category'] == 'VULNERABILITIES']
        assert findings and not any(f['ruleId'] in ('VULN.DISABLED', 'VULN.LOOKUP') for f in findings), findings
        advisories = [f['advisory']['id'] for f in findings if f.get('advisory')]
        if package == 'lodash':
            assert advisories, findings
        results[package] = {'version': version, 'module': next(module for module in result['modules'] if module['module'] == 'VULNERABILITIES'), 'advisories': advisories}
        expect(page.locator('#project-result-heading')).to_have_text(package)
    return results


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', default='http://127.0.0.1:4173')
    parser.add_argument('--baseline')
    parser.add_argument('--chromium-path', type=Path)
    parser.add_argument('--evidence', type=Path)
    parser.add_argument('--osv', action='store_true')
    args = parser.parse_args()
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=args.chromium_path, headless=True)
        page = browser.new_page(viewport={'width': 1440, 'height': 1040}, color_scheme='light', reduced_motion='reduce')
        page.set_default_timeout(12_000)
        result = osv(page, args.base) if args.osv else run(page, args.base, args.baseline, args.evidence)
        if args.evidence:
            args.evidence.mkdir(parents=True, exist_ok=True)
            target = 'osv-opt-in' if args.osv else 'browser-acceptance'
            (args.evidence / f'{target}.json').write_text(json.dumps(result, indent=2) + '\n')
        print(json.dumps(result, indent=2))
