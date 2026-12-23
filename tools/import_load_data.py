"""Import generated CSV fixtures into the local business database.

The script is intentionally boring: it copies the CSV files produced by
``generate_load_data.py`` into the MySQL container's secure_file_priv directory
and runs LOAD DATA INFILE. Duplicate primary keys are ignored so the same
fixture can be re-applied to an existing local volume.

Usage:
    python -X utf8 tools/import_load_data.py --profile functional
    python -X utf8 tools/import_load_data.py --profile stress
"""

import argparse
import subprocess
import sys
from pathlib import Path


TABLES = (
    (
        "enterprise_customer.csv",
        "enterprise_customer",
        "(id, enterprise_name, credit_code, industry, region, status)",
        "",
    ),
    (
        "user_account.csv",
        "user_account",
        "(id, enterprise_id, username, display_name, password_hash, status)",
        "",
    ),
    (
        "sales_order.csv",
        "sales_order",
        "(id, order_no, enterprise_id, product_id, manager_id, @campaign, "
        "quantity, total_amount, status, ordered_at)",
        "SET campaign_id = NULLIF(@campaign, '')",
    ),
    (
        "service_ticket.csv",
        "service_ticket",
        "(id, ticket_no, enterprise_id, created_by, assignee_id, category, "
        "priority, title, description, status, sla_deadline, @resolved, created_at)",
        "SET contract_id = NULL, resolved_at = NULLIF(@resolved, '')",
    ),
)


def run(command: list[str], stdin: str | None = None) -> str:
    result = subprocess.run(
        command,
        input=stdin,
        text=True,
        encoding="utf-8",
        capture_output=True,
    )
    if result.returncode != 0:
        raise SystemExit(
            f"command failed ({result.returncode}): {' '.join(command)}\n"
            f"stdout: {result.stdout}\nstderr: {result.stderr}"
        )
    return result.stdout


def build_sql(profile: str, remote_dir: str) -> str:
    statements = ["SET NAMES utf8mb4;"]
    for filename, table, columns, assignment in TABLES:
        statements.append(
            f"LOAD DATA INFILE '{remote_dir}/{filename}'\n"
            f"IGNORE INTO TABLE {table}\n"
            "CHARACTER SET utf8mb4\n"
            "FIELDS TERMINATED BY ',' OPTIONALLY ENCLOSED BY '\"'\n"
            "LINES TERMINATED BY '\\r\\n'\n"
            f"IGNORE 1 LINES {columns}"
            + (f"\n{assignment}" if assignment else "")
            + ";"
        )
    statements.append(
        "SELECT 'enterprise_customer', COUNT(*) FROM enterprise_customer UNION ALL "
        "SELECT 'user_account', COUNT(*) FROM user_account UNION ALL "
        "SELECT 'sales_order', COUNT(*) FROM sales_order UNION ALL "
        "SELECT 'service_ticket', COUNT(*) FROM service_ticket;"
    )
    return "\n".join(statements) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description="Import generated load-test CSV fixtures.")
    parser.add_argument("--profile", choices=("functional", "stress"), default="functional")
    parser.add_argument("--data-dir", type=Path, default=Path("test-data"))
    parser.add_argument("--container", default="enterprise-ops-platform-mysql-business")
    parser.add_argument("--database", default="business_db")
    parser.add_argument("--password", default="change-me-root",
                        help="local MySQL root password; demo default is change-me-root")
    parser.add_argument("--remote-dir", default="/var/lib/mysql-files")
    args = parser.parse_args()

    source = args.data_dir.resolve()
    missing = [filename for filename, _, _, _ in TABLES if not (source / filename).is_file()]
    if missing:
        raise SystemExit(
            f"missing fixtures in {source}: {', '.join(missing)}; "
            "run tools/generate_load_data.py first"
        )

    run(["docker", "exec", args.container, "mkdir", "-p", args.remote_dir])
    for filename, _, _, _ in TABLES:
        target = f"{args.container}:{args.remote_dir}/{filename}"
        run(["docker", "cp", str(source / filename), target])
        run(["docker", "exec", args.container, "chmod", "0644",
             f"{args.remote_dir}/{filename}"])

    sql = build_sql(args.profile, args.remote_dir)
    print(run(
        ["docker", "exec", "-i", args.container, "mysql",
         f"-uroot", f"-p{args.password}", "--default-character-set=utf8mb4", args.database],
        stdin=sql,
    ))
    print(f"Imported {args.profile} fixtures from {source}", file=sys.stderr)


if __name__ == "__main__":
    main()
