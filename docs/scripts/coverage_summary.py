"""Сводка покрытия по JaCoCo XML: python coverage_summary.py [путь к jacocoTestReport.xml] [N худших классов]."""
import sys
import xml.etree.ElementTree as ET

path = sys.argv[1] if len(sys.argv) > 1 else 'backend/build/reports/jacoco/test/jacocoTestReport.xml'
limit = int(sys.argv[2]) if len(sys.argv) > 2 else 40
root = ET.parse(path).getroot()

rows = []
for package in root.iter('package'):
    for cls in package.findall('class'):
        counters = {c.get('type'): (int(c.get('missed')), int(c.get('covered'))) for c in cls.findall('counter')}
        missed, covered = counters.get('LINE', (0, 0))
        if missed + covered:
            rows.append((missed, covered, cls.get('name')))

total = {c.get('type'): (int(c.get('missed')), int(c.get('covered'))) for c in root.findall('counter')}
for kind in ('LINE', 'BRANCH', 'INSTRUCTION', 'METHOD'):
    if kind in total:
        m, c = total[kind]
        print('%-12s %5.1f%%  (%d of %d)' % (kind, 100.0 * c / (m + c), c, m + c))
print()
print('missed covered class')
for missed, covered, name in sorted(rows, reverse=True)[:limit]:
    print('%6d %7d %s' % (missed, covered, name))
