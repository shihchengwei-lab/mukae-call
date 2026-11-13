#!/usr/bin/env python3
"""Offline summary of explicitly named JSON reports; never calls adb."""
import argparse
import json
import pathlib
from report_model import derive_report


def summarize(report):
    return derive_report(report)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=pathlib.Path, nargs='+')
    args = parser.parse_args()
    for path in args.reports:
        try:
            summary = summarize(json.loads(path.read_text(encoding='utf-8')))
        except (OSError, ValueError, TypeError, AttributeError) as failure:
            parser.error(f'{path.name}: invalid report ({type(failure).__name__})')
        print(json.dumps(summary, ensure_ascii=False))


if __name__ == '__main__':
    main()
