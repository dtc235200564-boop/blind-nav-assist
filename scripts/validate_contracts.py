"""Kiểm tra mọi file trong contracts/examples/ có đúng schema không.

Chạy:  python scripts/validate_contracts.py
Quy ước tên: <tên_schema>.<bất_kỳ>.json  ->  contracts/<tên_schema>.schema.json
"""
import json
import sys
from pathlib import Path

from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parent.parent
CONTRACTS = ROOT / "contracts"


def main() -> int:
    schemas = {}
    for path in sorted(CONTRACTS.glob("*.schema.json")):
        schema = json.loads(path.read_text(encoding="utf-8"))
        Draft202012Validator.check_schema(schema)
        schemas[path.name.removesuffix(".schema.json")] = Draft202012Validator(schema)
        print(f"[OK]   schema hợp lệ: {path.name}")

    failed = 0
    for path in sorted((CONTRACTS / "examples").glob("*.json")):
        name = path.name.split(".")[0]
        validator = schemas.get(name)
        if validator is None:
            print(f"[FAIL] {path.name}: không có schema '{name}'")
            failed += 1
            continue
        errors = list(validator.iter_errors(json.loads(path.read_text(encoding="utf-8"))))
        if errors:
            failed += 1
            for e in errors:
                print(f"[FAIL] {path.name}: {'/'.join(map(str, e.path)) or '(gốc)'}: {e.message}")
        else:
            print(f"[OK]   {path.name}")

    print("\nTẤT CẢ ĐẠT" if failed == 0 else f"\n{failed} file LỖI")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
