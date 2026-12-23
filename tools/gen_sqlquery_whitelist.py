"""从数据侧冻结数据字典生成 sql-query 白名单资源（M6）。

来源（只读，不改数据侧）：
  项目二/sentinel-ops/data/baseline_v2/catalog/data_dictionary.json
输出：
  platform-core/src/main/resources/sql-query/whitelist.json

用法：
  python -X utf8 tools/gen_sqlquery_whitelist.py            # 生成
  python -X utf8 tools/gen_sqlquery_whitelist.py --check    # 只校验差异（CI/回归用）

白名单纯粹是数据字典 `text2sql_allowed` / `text2sql_allowed_tables` / `text2sql_allowed_functions`
的冻结快照；数据侧新增需重新生成并评审。
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]
DICTIONARY = PROJECT_ONE.parent / "项目二" / "sentinel-ops" / "data" / "baseline_v2" / "catalog" / "data_dictionary.json"
OUTPUT = PROJECT_ONE / "platform-core" / "src" / "main" / "resources" / "sql-query" / "whitelist.json"


def build() -> dict:
    dictionary = json.loads(DICTIONARY.read_text(encoding="utf-8"))
    allowed_tables = set(dictionary["text2sql_allowed_tables"])
    tables: dict[str, list[str]] = {}
    excluded: dict[str, list[str]] = {}
    for table in dictionary["tables"]:
        name = table["name"]
        if name not in allowed_tables:
            continue
        cols = []
        for column in table["columns"]:
            if column.get("text2sql_allowed", column.get("text2sqlAllowed", False)):
                cols.append(column["name"])
            else:
                excluded.setdefault(name, []).append(column["name"])
        tables[name] = cols
    functions = dictionary["text2sql_allowed_functions"]
    return {
        "dictionaryVersion": dictionary["dictionaryVersion"],
        "datasetVersion": dictionary["datasetVersion"],
        "dataAsOf": dictionary["asOfDate"],
        "aggregateFunctions": functions["aggregates"],
        "scalarFunctions": functions["scalar"],
        "tables": tables,
        "excludedColumns": excluded,
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="只比较生成结果与已提交资源是否一致")
    args = ap.parse_args()
    expected = build()
    rendered = json.dumps(expected, ensure_ascii=False, indent=2) + "\n"
    if args.check:
        current = OUTPUT.read_text(encoding="utf-8") if OUTPUT.exists() else ""
        same = json.loads(current) == expected if current else False
        print(f"whitelist check: {'OK' if same else 'MISMATCH'} ({OUTPUT})")
        return 0 if same else 1
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(rendered, encoding="utf-8")
    print(f"written {OUTPUT}: {len(expected['tables'])} tables, "
          f"{sum(len(v) for v in expected['tables'].values())} columns, "
          f"{len(expected['aggregateFunctions'])} aggregate + {len(expected['scalarFunctions'])} scalar functions")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
