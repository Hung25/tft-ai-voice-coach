import csv
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

from research_lab.datahub.core import audit_riley, scan_wide, audit_video, digest, authorize
from research_lab.datahub.model import train
from research_lab.remote.telegram_menu import dispatch

HEADER=["match_id","placement","TFT7_TestUnitA","TFT7_TestUnitB",
        "TFT7_TestUnitA_item0","Set7_TestTrait","augment0"]


def write(path,header,rows):
    with path.open("w",newline="",encoding="utf-8") as f:
        w=csv.writer(f);w.writerow(header);w.writerows(rows)


class DataHubTests(unittest.TestCase):
    def setUp(self):
        self.tmp=TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)

    def wide(self,name="na1_challengers_12.12.450.4196_matches.csv",n=12):
        p=self.root/name
        data=[]
        for game in range(n):
            for rank in range(1,9):
                data.append([f"NA1_test{game}",rank,2 if rank<=4 else 1,2 if rank<=4 else 0,
                             "TEST_ITEM" if rank<=4 else "",1 if rank<=4 else 0,"TEST_AUGMENT"])
        write(p,HEADER,data)
        return p

    def manifest(self,files,**changes):
        data={"source":"kaggle-tft-matches","authorized_for_training":True,
              "upstream_rights_reviewed":True,"sparse_encoding_verified":True,
              "evidence":"Original synthetic fixture created for these tests",
              "files":{p.name:digest(p) for p in files},**changes}
        p=self.root/"rights.json";p.write_text(json.dumps(data));p.chmod(0o600)
        return p

    def test_riley_complete_only_and_data_quality(self):
        m=self.root/"matches.csv";p=self.root/"participants.csv"
        write(m,["match_id","game_datetime","game_version","tft_set_number"],
              [["NA1_A","2026-01-01T00:00:00+00:00","version-A",16],
               ["NA1_B","2026-01-02T00:00:00+00:00","version-B",4]])
        rows=[["NA1_A","anon_"+str(rank),rank,8] for rank in range(1,9)]+[["NA1_B","anon_1",1,1]]
        write(p,["match_id","puuid","placement","level"],rows)
        report=audit_riley(m,p)
        self.assertEqual(report["complete_lobbies"],1)
        self.assertEqual(report["excluded_lobbies"],1)
        self.assertEqual(report["final_level"]["8"]["top4_rate"],.5)
        self.assertNotIn("1",report["final_level"])
        self.assertNotIn("anon_",json.dumps(report))

    def test_wide_exact_overlap_and_conflicting_lobbies(self):
        p=self.wide();q=self.wide("na1_challengers_12.12.450.4196_2022-07-01_matches.csv")
        audit,data=scan_wide([p,q])
        self.assertEqual(audit["unique_lobbies"],12)
        self.assertEqual(audit["duplicate_or_conflicting_rows"],96)
        self.assertEqual(len(data),96)
        with q.open(newline="") as f:rows=list(csv.reader(f))
        rows[1][2]="1"
        write(q,rows[0],rows[1:])
        audit,data=scan_wide([p,q])
        self.assertEqual(audit["conflict_lobbies"],1)
        self.assertEqual(len(data),88)

    def test_wide_reject_mixed_build_for_same_match(self):
        p=self.wide();q=self.wide("na1_challengers_12.13.453.3037_matches.csv")
        audit,data=scan_wide([p,q])
        self.assertEqual(audit["conflict_lobbies"],12)
        self.assertEqual(data,[])

    def test_rights_gate_and_hash_tamper(self):
        p=self.wide()
        m=self.manifest([p],authorized_for_training=False)
        with self.assertRaises(ValueError):authorize(m,[p],"kaggle-tft-matches")
        m=self.manifest([p],sparse_encoding_verified=False)
        with self.assertRaises(ValueError):authorize(m,[p],"kaggle-tft-matches")
        m=self.manifest([p])
        self.assertEqual(authorize(m,[p],"kaggle-tft-matches")[p.name],digest(p))
        p.write_text(p.read_text()+"\n")
        with self.assertRaises(ValueError):authorize(m,[p],"kaggle-tft-matches")

    def test_cpu_model_group_split_and_no_overwrite(self):
        p=self.wide();m=self.manifest([p]);out=self.root/"model.json"
        model=train([p],m,out,build="12.12.450.4196")
        score=model["evaluation"]
        self.assertEqual(score["train_lobbies"]+score["test_lobbies"],12)
        self.assertEqual(score["test_rows"],score["test_lobbies"]*8)
        self.assertGreater(score["accuracy"],score["balanced_baseline"])
        self.assertLess(score["brier"],.25)
        with self.assertRaises(ValueError):train([p],m,out,build="12.12.450.4196")

    def test_video_duplicate_report_hash(self):
        from research_lab.tests.test_video_learning import report
        p=self.root/"report1.json";q=self.root/"report2.json"
        p.write_text(json.dumps(report("a"*64)));q.write_text(p.read_text())
        r=audit_video([p]);self.assertEqual(r["reports"][0]["reviewed"],3)
        with self.assertRaises(ValueError):audit_video([p,q])

    def test_telegram_catalog_readonly_allowlist(self):
        call=Mock()
        with patch.dict("os.environ",{"TFT_TELEGRAM_CHAT_ID":"42","TFT_TELEGRAM_USER_ID":"9"}):
            update={"callback_query":{"id":"q","data":"rl:data_audit","from":{"id":9},
                        "message":{"chat":{"id":42,"type":"private"},"message_id":11}}}
            self.assertTrue(dispatch(update,call))
            self.assertIn("998",call.call_args.args[1]["text"])
            update["callback_query"]["from"]["id"]=999
            self.assertFalse(dispatch(update,call))


if __name__=="__main__":unittest.main()
