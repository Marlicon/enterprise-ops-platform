"""Generate deterministic CSV data for local performance testing.

The generated files are intentionally written under test-data/, which is ignored
by Git. They are test fixtures, not production customer data.
"""

import argparse
import csv
import random
from datetime import datetime, timedelta
from pathlib import Path


PROFILES = {
    "functional": (100, 1000, 10000, 50000),
    "stress": (500, 50000, 100000, 250000),
}


def write_rows(path: Path, headers: list[str], rows) -> int:
    """Write one CSV table and return the number of generated rows."""
    with path.open("w", newline="", encoding="utf-8") as file:
        writer = csv.writer(file)
        writer.writerow(headers)
        count = 0
        for row in rows:
            writer.writerow(row)
            count += 1
    return count


def enterprise_rows(count: int):
    regions = ("华东", "华南", "华北", "西南")
    industries = ("软件和信息服务", "现代物流", "制造业", "金融服务")
    for offset in range(count):
        enterprise_id = 1000 + offset
        yield (
            enterprise_id,
            f"压测企业{enterprise_id}",
            f"LOAD-ENT-{enterprise_id:08d}",
            industries[offset % len(industries)],
            regions[offset % len(regions)],
            "ACTIVE",
        )


def order_rows(count: int, enterprise_count: int, seed: int):
    randomizer = random.Random(seed)
    statuses = ("PENDING_APPROVAL", "APPROVED", "REJECTED", "CANCELLED")
    base_time = datetime(2026, 1, 1, 8, 0)
    for offset in range(count):
        order_id = 10000 + offset
        enterprise_id = 1000 + (offset % enterprise_count)
        product_id = 1 + (offset % 2)
        quantity = 1 + randomizer.randrange(20)
        yield (
            order_id,
            f"LOAD-SO-{order_id:09d}",
            enterprise_id,
            product_id,
            2,
            "",
            quantity,
            f"{quantity * (1999 if product_id == 1 else 3999):.2f}",
            statuses[offset % len(statuses)],
            (base_time + timedelta(minutes=offset % 525600)).strftime("%Y-%m-%d %H:%M:%S"),
        )


def ticket_rows(count: int, enterprise_count: int):
    categories = ("CLOUD", "IOT", "NETWORK", "ACCOUNT")
    statuses = ("OPEN", "IN_PROGRESS", "RESOLVED", "CLOSED")
    base_time = datetime(2026, 1, 1, 9, 0)
    for offset in range(count):
        ticket_id = 10000 + offset
        enterprise_id = 1000 + (offset % enterprise_count)
        created_at = base_time + timedelta(minutes=offset % 525600)
        yield (
            ticket_id,
            f"LOAD-TK-{ticket_id:09d}",
            enterprise_id,
            3,
            5,
            categories[offset % len(categories)],
            "NORMAL",
            f"压测工单{ticket_id}",
            "Generated performance-test ticket",
            statuses[offset % len(statuses)],
            (created_at + timedelta(hours=24)).strftime("%Y-%m-%d %H:%M:%S"),
            "",
            created_at.strftime("%Y-%m-%d %H:%M:%S"),
        )


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate CSV fixtures for enterprise operations load tests.")
    parser.add_argument("--profile", choices=PROFILES, default="functional")
    parser.add_argument("--output", type=Path, default=Path("test-data"))
    args = parser.parse_args()

    enterprise_count, user_count, order_count, ticket_count = PROFILES[args.profile]
    args.output.mkdir(parents=True, exist_ok=True)

    # User rows are independent of the business API and make account/list queries realistic.
    user_rows = (
        (10000 + offset, 1000 + (offset % enterprise_count), f"load_user_{10000 + offset}",
         f"Load User {10000 + offset}", "{noop}load-test", "ACTIVE")
        for offset in range(user_count)
    )
    counts = {
        "enterprise_customer.csv": write_rows(
            args.output / "enterprise_customer.csv",
            ["id", "enterprise_name", "credit_code", "industry", "region", "status"],
            enterprise_rows(enterprise_count),
        ),
        "user_account.csv": write_rows(
            args.output / "user_account.csv",
            ["id", "enterprise_id", "username", "display_name", "password_hash", "status"],
            user_rows,
        ),
        "sales_order.csv": write_rows(
            args.output / "sales_order.csv",
            ["id", "order_no", "enterprise_id", "product_id", "manager_id", "campaign_id",
             "quantity", "total_amount", "status", "ordered_at"],
            order_rows(order_count, enterprise_count, 20261117),
        ),
        "service_ticket.csv": write_rows(
            args.output / "service_ticket.csv",
            ["id", "ticket_no", "enterprise_id", "created_by", "assignee_id", "category",
             "priority", "title", "description", "status", "sla_deadline", "resolved_at",
             "created_at"],
            ticket_rows(ticket_count, enterprise_count),
        ),
    }

    print(f"Generated {args.profile} profile in {args.output.resolve()}")
    for filename, count in counts.items():
        print(f"{filename}: {count} rows")


if __name__ == "__main__":
    main()
