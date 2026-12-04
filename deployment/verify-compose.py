"""Check the trusted ShipShape stack after `docker compose up --wait`."""
import argparse
import json
from pathlib import Path
import subprocess
import time
from urllib.request import Request, build_opener, ProxyHandler


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--docker', default='docker')
    parser.add_argument('--project', required=True)
    parser.add_argument('--port', type=int, default=4173)
    parser.add_argument('--workflow', action='store_true', help='Include and check this repository’s CI workflow')
    args = parser.parse_args()

    def docker(*command):
        return subprocess.check_output([args.docker, *command], text=True, timeout=15)

    ids = []
    services = {}
    for service in ('backend', 'frontend'):
        ident = docker('compose', '-p', args.project, 'ps', '-q', service).strip()
        assert ident, service
        ids.append(ident)
        container, = json.loads(docker('inspect', ident))
        host = container['HostConfig']
        assert container['Config']['User'].split(':')[0] not in ('', '0', 'root')
        assert host['ReadonlyRootfs'] and not host['Privileged'] and 'ALL' in host['CapDrop']
        assert 'no-new-privileges:true' in host['SecurityOpt']
        assert host['Memory'] > 0 and host['NanoCpus'] > 0 and host['PidsLimit'] > 0
        assert container['State']['Health']['Status'] == 'healthy'
        if service == 'backend':
            assert not host['PortBindings']
        else:
            assert host['PortBindings']['8080/tcp'][0]['HostIp'] == '127.0.0.1'
        services[service] = {'user': container['Config']['User'], 'health': 'healthy',
                             'memory_limit_bytes': host['Memory'], 'cpus': host['NanoCpus'] / 1e9}

    client = build_opener(ProxyHandler({}))
    base = f'http://127.0.0.1:{args.port}'
    start = time.monotonic()
    with client.open(base + '/api/health', timeout=8) as response:
        assert response.status == 200 and json.load(response)['status'] == 'UP'
    health_ms = round((time.monotonic() - start) * 1000, 1)
    with client.open(base, timeout=8) as response:
        assert b'<div id="root">' in response.read(65_536)
        assert response.headers['X-Content-Type-Options'] == 'nosniff'

    boundary = 'shipshape-compose-local-verification'
    payload = bytearray()
    files = ['compose.yml', 'backend/Dockerfile', 'frontend/Dockerfile', 'backend/.dockerignore', 'frontend/.dockerignore']
    if args.workflow:
        files.append('.github/workflows/verify.yml')
    for name in files:
        payload.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="files"; filename="{name}"\r\n'
                       'Content-Type: text/plain\r\n\r\n'.encode())
        payload.extend(Path(name).read_bytes() + b'\r\n')
    payload.extend(f'--{boundary}--\r\n'.encode())
    request = Request(base + '/api/projects/analyze/files', bytes(payload),
                      headers={'Content-Type': f'multipart/form-data; boundary={boundary}'})
    start = time.monotonic()
    with client.open(request, timeout=15) as response:
        report = json.load(response)
    project_ms = round((time.monotonic() - start) * 1000, 1)
    assert len(report['inventory']) == len(files) and not any(f['status'] == 'ERROR' for f in report['findings'])
    if args.workflow:
        checked = {f['ruleId']: f['status'] for f in report['findings'] if f['filePath'] == '.github/workflows/verify.yml'}
        assert all(checked.get(rule) == 'PASS' for rule in ('CICD-001', 'CICD-002', 'CICD-003', 'CICD-004', 'CICD-005', 'CICD-007')), checked
    samples = [json.loads(line) for line in docker('stats', '--no-stream', '--format', '{{json .}}', *ids).splitlines()]
    summary = {'services': services, 'health_ms': health_ms, 'self_analysis_ms': project_ms,
               'self_analysis_status': report['overallStatus'], 'coverage_complete': report['coverageComplete'],
               'module_statuses': {module['module']: module['status'] for module in report['modules']},
               'nonpassing_rules': sorted({f['ruleId'] for f in report['findings'] if f['status'] != 'PASS'}),
               'local_sample': {item['Name'].split('-')[-2]: {'memory': item['MemUsage'], 'cpu': item['CPUPerc']}
                                for item in samples}}
    print(json.dumps(summary, indent=2))


if __name__ == '__main__':
    main()
