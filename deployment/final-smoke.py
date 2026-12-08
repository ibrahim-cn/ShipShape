"""Bounded system verification against the trusted stack on loopback; no external requests."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
import json
from pathlib import Path
from threading import Barrier
from time import monotonic
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener
from zipfile import ZipFile, ZIP_DEFLATED

FIXTURES = Path('backend/src/test/resources')
BOUNDARY = 'shipshape-final-demo-validation'
MARKER = 'SyntheticFinalDemoValue234'


def fixture(risky):
    variant = 'risky' if risky else 'corrected'
    health = FIXTURES / 'health-reliability' / variant
    dependencies = FIXTURES / 'dependency-analysis' / variant
    names = ('Dockerfile', 'compose.yml', 'application-prod.yml' if risky else 'application-prod.properties')
    files = {name: (health / name).read_bytes() for name in names}
    for name in ('pom.xml', 'package.json', 'package-lock.json'):
        path = dependencies / name
        if path.exists():
            files[name] = path.read_bytes()
    files['.github/workflows/demo.yml'] = (FIXTURES / 'pipeline-analysis' / (variant + '.yml')).read_bytes()
    files['.gitignore'] = b'.env\nnode_modules/\ntarget/\n'
    files['.dockerignore'] = b'.env\n.git/\nnode_modules/\ntarget/\n'
    files['.env.example'] = b'APP_PASSWORD=\n'
    if risky:
        files['.env'] = ('APP_PASSWORD=' + MARKER + '\n').encode()
    return files


def request(base, files, zipped=False):
    if zipped:
        archive = BytesIO()
        with ZipFile(archive, 'w', ZIP_DEFLATED) as bundle:
            for path, body in files.items():
                bundle.writestr(path, body)
        files = {'fixture.zip': archive.getvalue()}
    part = 'archive' if zipped else 'files'
    payload = bytearray()
    for name, content in files.items():
        payload.extend(f'--{BOUNDARY}\r\nContent-Disposition: form-data; name="{part}"; filename="{name}"\r\n'
                       'Content-Type: application/octet-stream\r\n\r\n'.encode())
        payload.extend(content + b'\r\n')
    payload.extend(f'--{BOUNDARY}--\r\n'.encode())
    url = base + '/api/projects/analyze/' + ('zip' if zipped else 'files')
    return Request(url, bytes(payload), headers={'Content-Type': f'multipart/form-data; boundary={BOUNDARY}'})


def send(req):
    client = build_opener(ProxyHandler({}))
    start = monotonic()
    try:
        with client.open(req, timeout=15) as response:
            raw = response.read(4_194_305)
            assert len(raw) <= 4_194_304
            return response.status, json.loads(raw), round((monotonic() - start) * 1000, 1), raw
    except HTTPError as error:
        return error.code, None, round((monotonic() - start) * 1000, 1), b''


def summary(report):
    return {'overall': report['overallStatus'], 'coverage_complete': report['coverageComplete'],
            'findings': len(report['findings']), 'inventory_count': len(report['inventory']),
            'modules': {item['module']: item['status'] for item in report['modules']}}


def verify(base):
    results = {}
    checks = [('risky', True, False), ('corrected', False, False), ('corrected_zip', False, True)]
    for name, risky, zipped in checks:
        status, report, ms, raw = send(request(base, fixture(risky), zipped))
        assert status == 200 and report['source'] == ('ZIP_ARCHIVE' if zipped else 'MULTIPART_FILES')
        assert not report['coverageComplete'] and len(report['modules']) == 10
        assert MARKER.encode() not in raw and b'SyntheticPipelineLiteral987' not in raw
        assert not any(f['status'] == 'ERROR' for f in report['findings'])
        modules = summary(report)['modules']
        assert modules['HEALTH_RELIABILITY'] == ('WARNING' if risky else 'PASS'), modules
        assert modules['SECRETS'] == ('FAIL' if risky else 'PASS'), modules
        assert modules['DEPENDENCIES'] == ('FAIL' if risky else 'PASS'), modules
        assert modules['VULNERABILITIES'] == 'NOT_CHECKED' and 'VULNERABILITIES' in report['incompleteModules']
        assert any(f['ruleId'] == 'CICD-001' for f in report['findings'])
        results[name] = {'http': status, 'elapsed_ms': ms, **summary(report)}

    blocked = Request(base + '/api/checks/website', b'{"url":"http://localhost/"}',
                      headers={'Content-Type': 'application/json'})
    status, _, _, _ = send(blocked)
    assert status == 400
    results['blocked_destination_http'] = status

    # Two bounded rounds of three uploads; the latch-based admission tests handle deterministic saturation.
    bursts = []
    for _ in range(2):
        barrier = Barrier(3)

        def one(_):
            barrier.wait(timeout=5)
            status, _, ms, _ = send(request(base, fixture(False)))
            return {'status': status, 'elapsed_ms': ms}

        with ThreadPoolExecutor(max_workers=3) as pool:
            burst = list(pool.map(one, range(3)))
        assert all(row['status'] in (200, 503) for row in burst)
        assert any(row['status'] == 200 for row in burst)
        bursts.append(burst)
    results['concurrent_uploads'] = bursts
    status, health, _, _ = send(Request(base + '/api/health'))
    assert status == 200 and health['status'] == 'UP'
    results['recovered_health_http'] = status
    return results


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--port', type=int, default=4173)
    args = parser.parse_args()
    print(json.dumps(verify(f'http://127.0.0.1:{args.port}'), indent=2))
