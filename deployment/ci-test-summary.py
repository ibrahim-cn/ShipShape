"""Publish only bounded, safe identifiers for Maven test failures; no test output or inputs."""
from pathlib import Path
import re
from xml.etree import ElementTree


def main():
    failures = []
    reports = sorted(Path('backend/target/surefire-reports').glob('TEST-*.xml'))[:100]
    for path in reports:
        if path.stat().st_size > 2_000_000:
            continue
        try:
            suite = ElementTree.parse(path).getroot()
        except ElementTree.ParseError:
            continue
        for case in suite.findall('testcase'):
            if case.find('failure') is None and case.find('error') is None:
                continue
            name = f"{case.get('classname', '')}.{case.get('name', '').split('(', 1)[0]}"
            if re.fullmatch(r'[A-Za-z0-9_.$]{1,240}', name):
                failures.append(name)
            if len(failures) >= 10:
                break
        if len(failures) >= 10:
            break
    for name in failures:
        print(f'::error title=Backend test failure::{name}')
    if not failures:
        print('::notice title=Backend verification::No failing Surefire test identifiers were available; inspect authorized build logs.')


if __name__ == '__main__':
    main()
