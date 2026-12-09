"""Exercise the production frontend and packaged backend on loopback.

Run at the repository root after both builds. Requires Python Playwright and Chromium.
"""
from contextlib import ExitStack
import argparse
import json
from io import BytesIO
from pathlib import Path
import subprocess
import time
from urllib.error import URLError
from urllib.request import urlopen
from zipfile import ZipFile, ZIP_DEFLATED

from playwright.sync_api import expect, sync_playwright


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)


def start(stack, args, url, cwd=None):
    process = subprocess.Popen(args, cwd=cwd)
    stack.callback(stop, process)
    for _ in range(80):
        if process.poll() is not None:
            raise RuntimeError(f"Local test server stopped: {args[0]}")
        try:
            with urlopen(url, timeout=1) as response:
                if response.status == 200:
                    return
        except URLError:
            time.sleep(.15)
    raise RuntimeError(f"Local test server did not start: {url}")


def run(page, screenshot):
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.on('requestfailed', lambda request: errors.append(request.failure))
    def record_console(message):
        source = message.location['url']
        expected_error = ('a status of 400' in message.text
                          and source.endswith(('/api/checks/website', '/api/projects/analyze/zip')))
        if message.type == 'error' and not expected_error:
            errors.append(message.text)
    page.on('console', record_console)
    page.goto('http://127.0.0.1:4173')
    expect(page.get_by_role('heading', name='Check before you ship.')).to_be_visible()
    page.get_by_role('tab', name='Website Check').click()
    page.get_by_role('textbox', name='Website URL').fill('https://invalid host')
    with page.expect_response('**/api/checks/website') as response:
        page.get_by_role('button', name='Check Website').click()
    assert response.value.status == 400
    expect(page.get_by_role('alert')).to_contain_text('Check failed')

    website = {'url': 'https://example.invalid/?test=synthetic-query-tag', 'reachable': True,
               'httpStatusCode': 200, 'responseTimeMs': 20, 'httpsEnabled': True,
               'submittedUrlScheme': 'https', 'finalUrlScheme': 'https', 'overallStatus': 'PASS',
               'securityHeaders': [{'headerName': 'Content-Security-Policy', 'present': True, 'value': "default-src 'self'"}],
               'findings': []}
    page.route('**/api/checks/website', lambda route: route.fulfill(json=website))
    page.get_by_role('textbox', name='Website URL').fill(website['url'])
    page.get_by_role('button', name='Check Website').click()
    expect(page.get_by_role('heading', name='Website readiness check passed')).to_be_visible()
    with page.expect_download() as website_download:
        page.get_by_role('button', name='Download JSON report').click()
    assert 'synthetic-query-tag' not in website_download.value.path().read_text()
    page.unroute('**/api/checks/website')

    page.get_by_role('tab', name='Website Check').focus()
    page.keyboard.press('ArrowRight')
    expect(page.get_by_role('tab', name='Dockerfile Analysis')).to_be_focused()
    page.get_by_role('textbox', name='Dockerfile content').fill('FROM node:20\nHEALTHCHECK CMD []\n')
    with page.expect_response('**/api/checks/dockerfile') as response:
        page.get_by_role('button', name='Analyze Dockerfile').click()
    assert response.value.status == 200
    expect(page.locator('#dockerfile-result-heading')).to_be_visible()

    page.get_by_role('tab', name='Project Analysis').click()
    fixture = Path('backend/src/test/resources/health-reliability/corrected')
    files = [fixture / name for name in ('Dockerfile', 'compose.yml', 'application-prod.properties')]
    page.locator('#project-files').set_input_files(files)
    page.locator('#project-name').fill('readiness-smoke')
    with page.expect_response('**/api/projects/analyze/files') as response:
        page.get_by_role('button', name='Analyze Project', exact=True).click()
    assert response.value.status == 200
    report = response.value.json()
    expect(page.locator('#project-result-heading')).to_have_text('readiness-smoke')
    expect(page.locator('[aria-label="Module summaries"] li')).to_have_count(len(report['modules']))
    expect(page.locator('[aria-label="Uploaded file inventory"] li')).to_have_count(3)
    expect(page.get_by_text('Incomplete analysis coverage.', exact=False)).to_be_visible()
    score_section = page.get_by_role('region', name='Readiness Score')
    expect(score_section).to_contain_text('Provisional')
    expect(score_section).to_contain_text('Module coverage')
    with page.expect_download() as download:
        page.get_by_role('button', name='Download JSON report').click()
    exported = json.loads(download.value.path().read_text())
    assert download.value.suggested_filename == 'shipshape-project-report.json'
    assert exported['analysisType'] == 'project' and exported['schemaVersion'] == 1
    assert exported['overallStatus'] == report['overallStatus'] and exported['coverage']['complete'] is False
    assert exported['readiness']['state'] == 'provisional' and len(exported['inventory']) == 3
    assert len(exported['findings']) == len(report['findings'])
    expect(page.locator('[aria-label="Counts by status"] dt')).to_have_count(6)
    expect(page.get_by_role('button', name='Next', exact=True)).to_be_visible()
    page.get_by_role('button', name='Next', exact=True).click()
    expect(page.get_by_role('status').filter(has_text='Showing 31')).to_be_visible()
    page.get_by_label('Module', exact=True).select_option('HEALTH_RELIABILITY')
    page.get_by_label('Status', exact=True).select_option('PASS')
    page.get_by_label('Severity', exact=True).select_option('INFO')
    query = page.get_by_role('searchbox', name='Search findings')
    query.fill('HEALTH-004')
    result = page.get_by_role('table', name='Project findings').locator('tbody tr')
    expect(result).to_have_count(1)
    summary = result.locator('summary')
    summary.focus()
    page.keyboard.press('Enter')
    expect(result.locator('details')).to_have_attribute('open', '')
    expect(result).to_contain_text('Suggested action:')
    if screenshot:
        screenshot.parent.mkdir(parents=True, exist_ok=True)
        page.locator('#project-findings-heading').scroll_into_view_if_needed()
        page.screenshot(path=screenshot)
    query.fill('unused-test-term-1987')
    expect(page.get_by_text('No matching findings.')).to_be_visible()
    page.set_viewport_size({'width': 390, 'height': 844})
    assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth')

    archive = BytesIO()
    with ZipFile(archive, 'w', ZIP_DEFLATED) as output:
        for path in files:
            output.write(path, 'fixture/' + path.name)
    page.get_by_text('Upload a ZIP instead', exact=True).click()
    page.locator('#project-zip').set_input_files({'name': 'fixture.zip', 'mimeType': 'application/zip', 'buffer': archive.getvalue()})
    page.locator('#zip-name').fill('zip-smoke')
    zip_requests = []
    page.on('request', lambda request: zip_requests.append(request) if request.url.endswith('/api/projects/analyze/zip') else None)
    with page.expect_response('**/api/projects/analyze/zip') as response:
        page.locator('#project-zip').evaluate('(input) => { input.form.requestSubmit(); input.form.requestSubmit(); }')
    assert response.value.status == 200 and response.value.json()['source'] == 'ZIP_ARCHIVE'
    assert len(zip_requests) == 1
    expect(page.locator('#project-result-heading')).to_have_text('zip-smoke')
    expect(page.locator('[aria-label="Uploaded file inventory"]')).to_contain_text('fixture/Dockerfile')
    page.locator('#zip-name').fill('edited-after-zip')
    expect(page.locator('#project-result-heading')).to_have_count(0)
    expect(page.get_by_role('button', name='Download JSON report')).to_have_count(0)
    page.locator('#project-zip').set_input_files({'name': 'invalid.zip', 'mimeType': 'application/zip', 'buffer': b'fixture'})
    with page.expect_response('**/api/projects/analyze/zip') as response:
        page.get_by_role('button', name='Analyze ZIP', exact=True).click()
    assert response.value.status == 400
    expect(page.get_by_role('alert')).to_contain_text(response.value.json()['error'])
    page.get_by_role('tab', name='Dockerfile Analysis').click()
    expect(page.locator('#dockerfile-content')).to_have_value('FROM node:20\nHEALTHCHECK CMD []\n')
    page.locator('#dockerfile-content').fill('FROM alpine:3.22\n')
    expect(page.locator('#dockerfile-result-heading')).to_have_count(0)
    assert not errors, errors


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--chromium-path', type=Path)
    parser.add_argument('--screenshot', type=Path)
    parser.add_argument('--external-servers', action='store_true')
    args = parser.parse_args()
    with ExitStack() as stack:
        if not args.external_servers:
            start(stack, ['java', '-jar', 'backend/target/backend-0.0.1-SNAPSHOT.jar', '--server.address=127.0.0.1'],
                  'http://127.0.0.1:8080/api/health')
            start(stack, ['node', 'node_modules/vite/bin/vite.js', 'preview', '--host', '127.0.0.1', '--port', '4173', '--strictPort'],
                  'http://127.0.0.1:4173/', 'frontend')
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(executable_path=args.chromium_path, headless=True)
            page = browser.new_page(viewport={'width': 1440, 'height': 1100})
            page.set_default_timeout(8_000)
            run(page, args.screenshot)
            browser.close()
    print('Browser smoke passed: website, Dockerfile, multipart and ZIP, scoring, export, filtering, keyboard details and mobile layout.')
