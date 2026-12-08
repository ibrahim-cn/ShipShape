"""Bounded loopback workload for the trusted Compose release candidate."""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
import json
import math
import runpy
import subprocess
from threading import Barrier
from time import monotonic, sleep
from urllib.request import Request


def timings(values):
    ordered = sorted(values)
    return {f'p{percentile}_ms': ordered[math.ceil(len(ordered) * percentile / 100) - 1]
            for percentile in (50, 95, 100)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', required=True)
    parser.add_argument('--docker', default='docker')
    parser.add_argument('--port', type=int, default=4173)
    args = parser.parse_args()
    base = f'http://127.0.0.1:{args.port}'
    smoke = runpy.run_path('deployment/final-smoke.py')
    files = smoke['fixture'](False)
    files.update({f'notes/sample-{index}.txt': b'Inert audit workload.\n' * 3000 for index in range(12)})
    request = smoke['request'](base, files)
    send = smoke['send']

    def docker(*command):
        return subprocess.check_output([args.docker, *command], text=True, timeout=10)

    backend = docker('compose', '-p', args.project, 'ps', '-q', 'backend').strip()
    assert backend

    def sample():
        start = monotonic()
        data = docker('exec', backend, 'sh', '-ec', '''
            for metric in memory.current memory.peak pids.current pids.peak; do
                if [ -r "/sys/fs/cgroup/$metric" ]; then
                    read -r number < "/sys/fs/cgroup/$metric"
                    printf '%s %s\\n' "$metric" "$number"
                fi
            done
            while read -r key value; do
                if [ "$key" = usage_usec ]; then printf '%s %s\\n' "$key" "$value"; fi
            done < /sys/fs/cgroup/cpu.stat
            printf 'upload_parts %s\\n' "$(find /tmp -type f -name 'upload_*.tmp' | wc -l)"
        ''')
        return (start + monotonic()) / 2, {name: int(value) for name, value in (line.split() for line in data.splitlines())}

    def upload():
        status, result, elapsed, _ = send(request)
        assert status in (200, 503), status
        if status == 200:
            assert len(result['inventory']) == len(files) and not any(f['status'] == 'ERROR' for f in result['findings'])
        return status, elapsed

    def health():
        status, result, elapsed, _ = send(Request(base + '/api/health'))
        assert status == 200 and result['status'] == 'UP'
        return elapsed

    for _ in range(3):
        assert upload()[0] == 200
    before_time, before = sample()
    assert before['upload_parts'] == 0
    start = monotonic()
    steady = [upload() for _ in range(12)]
    assert all(status == 200 for status, _ in steady)
    burst = []
    health_ms = []
    with ThreadPoolExecutor(max_workers=7) as pool:
        for _ in range(8):
            barrier = Barrier(7)

            def simultaneous(operation):
                barrier.wait(timeout=4)
                return operation()

            jobs = [pool.submit(simultaneous, upload) for _ in range(6)]
            probe = pool.submit(simultaneous, health)
            burst.extend(job.result(timeout=20) for job in jobs)
            health_ms.append(probe.result(timeout=20))
    elapsed = monotonic() - start
    after_time, after = sample()
    for _ in range(5):
        if after['upload_parts'] == 0:
            break
        sleep(.1)
        after_time, after = sample()
    assert after['upload_parts'] == 0
    statuses = Counter(status for status, _ in burst)
    assert statuses[503] and statuses[200]
    assert upload()[0] == 200
    print(json.dumps({'files_per_request': len(files), 'upload_bytes': len(request.data),
                      'sequential': {'200': len(steady), **timings([ms for _, ms in steady])},
                      'concurrent_statuses': statuses,
                      'accepted': timings([ms for status, ms in burst if status == 200]),
                      'capacity_rejection': timings([ms for status, ms in burst if status == 503]),
                      'concurrent_health': {'200': len(health_ms), **timings(health_ms)},
                      'idle_after_health_ms': health(), 'workload_seconds': round(elapsed, 3),
                      'cpu_consumed_seconds': round((after['usage_usec'] - before['usage_usec']) / 1_000_000, 3),
                      'cpu_sample_interval_seconds': round(after_time - before_time, 3),
                      'approx_backend_cpu_percent_of_one_core': round((after['usage_usec'] - before['usage_usec']) / (after_time - before_time) / 10_000, 2),
                      'cgroup_before': before, 'cgroup_after': after}, indent=2))


if __name__ == '__main__':
    main()
