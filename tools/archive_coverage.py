#!/usr/bin/env python3
"""Read an owned, stopped debug app's local catalogue; emit counts and reason codes only."""
import argparse
import json
import sqlite3
from pathlib import Path

SOURCE = "polskie-radio-public-web"


def coverage(conn):
    conn.row_factory = sqlite3.Row
    if conn.execute("pragma user_version").fetchone()[0] not in {6, 7, 8}:
        raise ValueError("Expected PRPlus archive schema version 6, 7 or 8")
    rows = {}

    def programme(station, category):
        return rows.setdefault((station, category), {
            "station": station, "category": category, "reported_articles": None,
            "expected_pages": None, "observed_pages": [], "pending_pages": [], "legacy_pages_requiring_verification": [], "gaps": [],
            "indexed_unique_articles": 0, "declared_https_static_prsa_mp3": 0,
            "missing_declaration": 0, "unsupported_declaration": 0,
            "other_unavailable": 0, "verified_playback": None,
        })
    for lane in conn.execute("SELECT station,category,reported FROM public_lane ORDER BY station,category"):
        row = programme(lane["station"], lane["category"])
        row["reported_articles"] = lane["reported"]
        if lane["category"] == 0:
            row["expected_pages"] = 1
        elif lane["reported"] is not None:
            row["expected_pages"] = max(1, (lane["reported"] + 9) // 10)
    for ticket in conn.execute("SELECT station,category,page,outcome FROM public_page ORDER BY station,category,page"):
        row = programme(ticket["station"], ticket["category"])
        if ticket["outcome"] == "OK":
            row["observed_pages"].append(ticket["page"])
        elif ticket["outcome"] == "LEGACY":
            row["legacy_pages_requiring_verification"].append(ticket["page"])
            row["pending_pages"].append(ticket["page"])
        elif ticket["outcome"] is None:
            row["pending_pages"].append(ticket["page"])
        else:
            row["gaps"].append({"page": ticket["page"], "reason": ticket["outcome"]})
    # Include preserved v4 programme/episode rows even if they have not been scheduled yet.
    for item in conn.execute("""SELECT p.source_id, COUNT(e.row_id) AS articles, COUNT(e.media_reference) AS refs,
          COUNT(CASE WHEN e.row_id IS NOT NULL AND e.media_reference IS NULL AND e.unavailable_reason IS NULL THEN 1 END) AS missing,
          COUNT(CASE WHEN e.unavailable_reason IN ('UNSUPPORTED_LOCATOR','AMBIGUOUS_RECORDINGS') THEN 1 END) AS unsupported
          FROM archive_entry p LEFT JOIN archive_entry e ON e.source=p.source AND e.kind='EPISODE'
          AND e.parent_kind='PROGRAMME' AND e.parent_id=p.source_id
          WHERE p.source=? AND p.kind='PROGRAMME' GROUP BY p.source_id""", (SOURCE,)):
        station, sep, category = item["source_id"].partition(":")
        if not sep or not category.isdigit() or not station.isascii() or not station.isalnum():
            raise ValueError("Unrecognized stable programme identity; not rendering raw source fields")
        row = programme(station, int(category))
        row.update(indexed_unique_articles=item["articles"], declared_https_static_prsa_mp3=item["refs"],
                   missing_declaration=item["missing"], unsupported_declaration=item["unsupported"],
                   other_unavailable=item["articles"] - item["refs"] - item["missing"] - item["unsupported"])
    for row in rows.values():
        row["state"] = ("gap" if row["gaps"] else "pending" if row["pending_pages"] else
                        "observed" if row["observed_pages"] else "not_yet_scheduled")
    return {"source": SOURCE, "historical_denominator": None, "playback_tested_by_this_report": False,
            "directories_and_programmes": [rows[key] for key in sorted(rows)]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    args = parser.parse_args()
    with sqlite3.connect(args.database.resolve().as_uri() + "?mode=ro", uri=True) as conn:
        print(json.dumps(coverage(conn), indent=2, ensure_ascii=True))


if __name__ == "__main__":
    main()
