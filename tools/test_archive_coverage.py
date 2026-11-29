import sqlite3
import unittest
from archive_coverage import SOURCE, coverage


class ReportTest(unittest.TestCase):
    def test_every_discovery_including_legacy_and_gaps_without_audio_or_urls(self):
        with sqlite3.connect(":memory:") as db:
            db.executescript("""
                PRAGMA user_version=6;
                CREATE TABLE public_lane(station,category,reported);
                CREATE TABLE public_page(station,category,page,outcome);
                CREATE TABLE archive_entry(row_id INTEGER PRIMARY KEY,source,kind,source_id,parent_kind,parent_id,media_reference,unavailable_reason);
                INSERT INTO public_lane VALUES('trojka',0,NULL),('trojka',9101,312);
                INSERT INTO public_page VALUES('trojka',0,1,'OK'),('trojka',9101,1,'OK'),('trojka',9101,2,'INVALID_METADATA'),('trojka',9101,3,NULL);
            """)
            for id_ in ['trojka:9101','dwojka:755']:
                db.execute("insert into archive_entry(source,kind,source_id) values (?,'PROGRAMME',?)", (SOURCE,id_))
            for id_,ref,reason in [('1','mp3:private-not-rendered',None),('2',None,None),('3',None,'UNSUPPORTED_LOCATOR')]:
                db.execute("""insert into archive_entry(source,kind,source_id,parent_kind,parent_id,media_reference,unavailable_reason)
                               values (?,'EPISODE',?,'PROGRAMME','trojka:9101',?,?)""",(SOURCE,id_,ref,reason))
            report = coverage(db)
        old, directory, current = report["directories_and_programmes"]
        self.assertEqual(old["state"],"not_yet_scheduled")
        self.assertEqual(directory["state"],"observed")
        self.assertEqual((current["expected_pages"], current["indexed_unique_articles"]),(32,3))
        self.assertEqual((current["declared_https_static_prsa_mp3"],current["missing_declaration"],current["unsupported_declaration"]),(1,1,1))
        self.assertEqual(current["gaps"],[{"page":2,"reason":"INVALID_METADATA"}])
        self.assertEqual(current["pending_pages"],[3])
        self.assertIsNone(current["verified_playback"])
        self.assertNotIn("private-not-rendered",str(report))
        self.assertFalse(report["playback_tested_by_this_report"])
