#!/usr/bin/env python3
"""Purge BigQuery telemetry rows older than the configured retention window (default: 365 days).

Usage:
  python scripts/stats/cleanup_old_telemetry.py --dry-run
  python scripts/stats/cleanup_old_telemetry.py --apply --retention-days 365
"""

import argparse
import os
import sys

from google.cloud import bigquery

DEFAULT_PROJECT_ID = "freerouting-analytics"
DEFAULT_DATASET_ID = "freerouting_application"
DEFAULT_RETENTION_DAYS = 365


def cleanup_dataset(
    client: bigquery.Client,
    project_id: str,
    dataset_id: str,
    retention_days: int,
    apply_changes: bool,
) -> int:
    """Count or delete rows older than ``retention_days`` across all tables with ``received_at``."""
    dataset_ref = f"{project_id}.{dataset_id}"
    tables = list(client.list_tables(dataset_ref))
    total_affected = 0

    for table_item in tables:
        table = client.get_table(table_item.reference)
        if table.table_type != "TABLE":
            continue

        column_names = {field.name for field in table.schema}
        if "received_at" not in column_names:
            continue

        fq_table = f"`{project_id}.{dataset_id}.{table.table_id}`"
        job_config = bigquery.QueryJobConfig(
            query_parameters=[
                bigquery.ScalarQueryParameter("retention_days", "INT64", retention_days)
            ]
        )

        if apply_changes:
            query = (
                f"DELETE FROM {fq_table} "
                "WHERE received_at < TIMESTAMP_SUB(CURRENT_TIMESTAMP(), INTERVAL @retention_days DAY)"
            )
            job = client.query(query, job_config=job_config)
            job.result()
            affected = job.num_dml_affected_rows or 0
            print(f"[DELETED] {fq_table}: {affected} rows")
            total_affected += affected
        else:
            query = (
                f"SELECT COUNT(*) AS cnt FROM {fq_table} "
                "WHERE received_at < TIMESTAMP_SUB(CURRENT_TIMESTAMP(), INTERVAL @retention_days DAY)"
            )
            rows = list(client.query(query, job_config=job_config).result())
            count = rows[0]["cnt"] if rows else 0
            print(f"[DRY-RUN] {fq_table}: {count} rows eligible for deletion")
            total_affected += count

    return total_affected


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Delete BigQuery telemetry rows older than the retention period."
    )
    parser.add_argument("--project-id", default=os.getenv("BIGQUERY_PROJECT_ID", DEFAULT_PROJECT_ID))
    parser.add_argument("--dataset-id", default=os.getenv("BIGQUERY_DATASET_ID", DEFAULT_DATASET_ID))
    parser.add_argument("--retention-days", type=int, default=DEFAULT_RETENTION_DAYS)
    parser.add_argument(
        "--apply",
        action="store_true",
        help="Actually execute DELETE statements. Without this flag, runs in dry-run mode.",
    )
    args = parser.parse_args()

    if args.retention_days <= 0:
        print("Error: --retention-days must be a positive integer.", file=sys.stderr)
        return 2

    client = bigquery.Client(project=args.project_id)
    total = cleanup_dataset(
        client=client,
        project_id=args.project_id,
        dataset_id=args.dataset_id,
        retention_days=args.retention_days,
        apply_changes=args.apply,
    )
    mode = "deleted" if args.apply else "eligible for deletion"
    print(f"Total rows {mode} (older than {args.retention_days} days): {total}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
