import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
from research_lab.checkpoint import atomic_json
from research_lab.video.engine import (FIELDS, hint, parse_ocr, agree, review, validate_report,
                                      load_calibration, file_digest, load_json)
from research_lab.video.learner import examples, train, predict
from research_lab.video.jobs import prepare, status, start
from research_lab.remote.telegram_menu import dispatch, compact_commands
from research_lab.video.telegram_upload import accept_video


def report(digest, *, confirmed=True, patch="test"):
    rows = []
    for i, (hp, gold, level, label) in enumerate(((90, 50, 4, None), (85, 45, 4, "spend"),
                                                  (50, 20, 6, "level_up"), (40, 20, 6, "hold"))):
        rows.append({"timestamp_ms": i*1000, "fields": {k: {"value": v, "confidence": 95.0}
                     for k, v in zip(FIELDS, (hp, gold, level))},
                     "hint": "state_changed", "label": label, "confirmed": confirmed and i > 0})
    return {"schema": 1, "video_sha256": digest, "patch": patch, "layout": "synthetic",
            "duration_ms": 4000, "min_confidence": 70, "samples": rows}


ENV = {"TFT_TELEGRAM_CHAT_ID": "42", "TFT_TELEGRAM_USER_ID": "9", "TFT_RESEARCH_ALLOW_VIDEO": "1"}


def msg(text="/research", sender=9, kind="private", **extra):
    return {"message": {"chat": {"id": 42, "type": kind}, "from": {"id": sender}, "text": text, **extra}}


def callback(data, sender=9):
    return {"callback_query": {"id": "query", "data": data, "from": {"id": sender},
             "message": {"chat": {"id": 42, "type": "private"}, "message_id": 11}}}


def button(call, prefix):
    for row in call.call_args.args[1]["reply_markup"]["inline_keyboard"]:
        for b in row:
            if b["callback_data"].startswith(prefix):
                return b["callback_data"]
    raise AssertionError(prefix)


class VideoTests(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def test_ocr_strict_confidence_and_range(self):
        def tsv(value, confidence):
            return ("header\n5\t1\t1\t1\t1\t1\t0\t0\t20\t10\t"+str(confidence)+"\t"+str(value)+"\n").encode()
        self.assertEqual(parse_ocr(tsv(42, 93), "hp")["value"], 42)
        self.assertIsNone(parse_ocr(tsv(101, 93), "hp"))
        self.assertIsNone(parse_ocr(tsv(8, 55), "level"))
        self.assertIsNone(parse_ocr(tsv("1o", 99), "gold"))
        self.assertIsNone(parse_ocr(tsv(8, 95)+tsv(9, 95), "level"))
        self.assertIsNone(hint(None, {"hp": 1, "gold": 5, "level": 1}))
        self.assertIsNone(agree([{"value": 70, "confidence": 86}, {"value": 76, "confidence": 96}]))

    def test_review_and_never_train_hints(self):
        path = self.root / "report.json"
        r = report("a"*64, confirmed=False)
        atomic_json(path, r)
        self.assertEqual(examples(validate_report(r)), [])
        review(path, 1000, "spend")
        self.assertEqual(len(examples(validate_report(load_json(path)))), 1)
        with self.assertRaises(ValueError):
            review(path, 0, "hold")
        r["samples"][2]["fields"]["hp"] = None
        atomic_json(path, r)
        with self.assertRaises(ValueError):
            review(path, 2000, "level_up")

    def test_grouped_training_and_prediction(self):
        paths = []
        for char in "abcde":
            p = self.root / (char+".json")
            atomic_json(p, report(char*64))
            paths.append(p)
        output = self.root / "model.json"
        model = train(paths, output, patch="test")
        self.assertTrue(output.exists())
        self.assertFalse(set(model["train_videos"]) & set(model["test_videos"]))
        self.assertEqual(model["evaluation"]["train_samples"], 12)
        self.assertEqual(model["evaluation"]["test_samples"], 3)
        self.assertAlmostEqual(sum(predict(model, {"hp": 82, "gold": 30, "level": 4}).values()), 1, places=5)
        with self.assertRaises(ValueError):
            train([paths[0], paths[0]], self.root/"dup.json", patch="test")
        with self.assertRaises(ValueError):
            train(paths, self.root/"mixed.json", patch="other")

    def test_bad_calibration_report_or_file(self):
        cfg = self.root / "bad.json"
        atomic_json(cfg, {"patch":"a", "layout":"a", "regions":{k:[0.9,0,0.2,1] for k in FIELDS}})
        with self.assertRaises(ValueError):
            load_calibration(cfg)
        r = report("a"*64)
        r["samples"][1]["fields"]["gold"]["confidence"] = 10
        with self.assertRaises(ValueError):
            validate_report(r)
        path = self.root/"source.mp4"
        path.write_bytes(b"dummy")
        symlink = self.root/"link.mp4"
        symlink.symlink_to(path)
        with self.assertRaises(ValueError):
            file_digest(symlink)

    def test_status_private_dirs(self):
        prepare(self.root)
        self.assertEqual(status(self.root)["job"]["state"], "idle")
        atomic_json(self.root/"job.json", {"state":"running"})
        self.assertEqual(status(self.root)["job"]["state"], "interrupted")
        self.root.chmod(0o755)
        with self.assertRaises(ValueError):
            prepare(self.root)
        self.root.chmod(0o700)

    def test_video_job_actual_process_and_lock(self):
        import fcntl
        import sys
        import time
        prepare(self.root)
        atomic_json(self.root/"calibration.json", {"patch":"test","layout":"test",
                    "regions":{k:[0,0,0.2,0.2] for k in FIELDS}})
        with (self.root/"job.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.assertIn("Đang có", start(self.root, "analyze"))
        with patch.dict(os.environ, {"TFT_RESEARCH_VIDEO_PYTHON":sys.executable}):
            self.assertIn("Đã nhận", start(self.root, "analyze"))
            deadline = time.monotonic()+10
            while time.monotonic() < deadline:
                state = status(self.root)["job"]
                if state["state"] != "running":
                    break
                time.sleep(.05)
            self.assertEqual(state["state"], "completed")
            self.assertIn("Không có video mới", state["result"]["message"])

    def test_menu_video_job_must_wait_for_selfplay(self):
        call = Mock()
        with patch.dict(os.environ, {**ENV, "TFT_TELEGRAM_API_TOKEN_FILE":str(self.root/"token")}), patch(
            "research_lab.remote.telegram_menu.read_tokens", return_value=("dummy",)), patch(
            "research_lab.remote.telegram_menu.LocalApi") as api, patch(
            "research_lab.video.jobs.start") as start_job:
            api.return_value.call.return_value = {"training":{"state":"running"}}
            dispatch(callback("rl:analyze"), call)
            dispatch(callback(button(call,"rl:ok:")), call)
            self.assertIn("Tạm dừng", call.call_args.args[1]["text"])
            start_job.assert_not_called()

    def test_compact_command_list_keeps_other_bot_commands(self):
        old = [{"command":"status","description":"server"},
               {"command":"build","description":"build APK"},
               {"command":"research_status","description":"AI"},
               {"command":"research_train","description":"training"}]
        new = compact_commands(old)
        self.assertEqual([x["command"] for x in new], ["status", "build", "research"])
        self.assertEqual(len(old), 4)

    def test_menu_navigation_security_and_single_use_confirmation(self):
        call = Mock()
        with patch.dict(os.environ, ENV), patch("research_lab.remote.telegram_menu.handle_from_env", return_value="OK") as legacy:
            self.assertFalse(dispatch(msg(sender=7), call))
            self.assertFalse(dispatch(msg(kind="group"), call))
            call.assert_not_called()
            self.assertTrue(dispatch(msg(), call))
            self.assertEqual(call.call_args.args[0], "sendMessage")
            self.assertEqual(len(call.call_args.args[1]["reply_markup"]["inline_keyboard"]), 3)
            self.assertTrue(dispatch(callback("rl:training"), call))
            self.assertEqual(call.call_args_list[-2].args[0], "answerCallbackQuery")
            self.assertEqual(call.call_args.args[0], "editMessageText")
            dispatch(callback("rl:train1000"), call)
            nonce = button(call, "rl:ok:")
            self.assertFalse(dispatch(callback(nonce, 123), call))
            legacy.assert_not_called()
            dispatch(callback(nonce), call)
            self.assertEqual(legacy.call_args.args[0]["message"]["text"], "/research_train 1000")
            dispatch(callback(nonce), call)
            self.assertEqual(legacy.call_count, 1)
            dispatch(callback("rl:stop"), call)
            nonce = button(call, "rl:ok:")
            dispatch(callback(button(call, "rl:cancel:")), call)
            dispatch(callback(nonce), call)
            self.assertEqual(legacy.call_count, 1)

    def test_menu_review_writes_only_on_authorized_selection(self):
        prepare(self.root)
        path = self.root/"reports"/"a.json"
        atomic_json(path, report("a"*64, confirmed=False))
        call = Mock()
        with patch.dict(os.environ, {**ENV, "TFT_RESEARCH_VIDEO_DIR": str(self.root)}):
            dispatch(callback("rl:review_next"), call)
            nonce = button(call, "rl:rv:")
            self.assertFalse(dispatch(callback(nonce, sender=99), call))
            self.assertEqual(examples(load_json(path)), [])
            dispatch(callback(nonce), call)
            self.assertEqual(len(examples(load_json(path))), 1)
            dispatch(callback(nonce), call)
            self.assertEqual(len(examples(load_json(path))), 1)

    def test_video_upload_opt_in_and_bounds(self):
        call = Mock()
        update = msg(caption="/research_video", video={"file_id":"a","file_unique_id":"b","file_size":100})
        with patch.dict(os.environ, {**ENV, "TFT_RESEARCH_ALLOW_VIDEO":"0"}), patch(
                "research_lab.video.telegram_upload.accept_video") as upload:
            dispatch(update, call)
            upload.assert_not_called()
        token = self.root/"token"
        token.write_text("123:dummy")
        token.chmod(0o600)
        with patch("research_lab.video.telegram_upload.build_opener") as opener:
            with self.assertRaises(ValueError):
                accept_video({"file_id":"a","file_unique_id":"b","file_size":20_000_001}, self.root, token)
            opener.assert_not_called()

    def test_video_upload_download_size_and_redirect_safety(self):
        import io
        token = self.root/"token"
        token.write_text("123:dummy")
        token.chmod(0o600)
        media = {"file_id":"a","file_unique_id":"some-id","file_size":4}
        metadata = b'{"ok":true,"result":{"file_path":"videos/file_1.mp4","file_size":4}}'
        with patch("research_lab.video.telegram_upload.build_opener") as opener:
            opener.return_value.open.side_effect = [io.BytesIO(metadata), io.BytesIO(b"data")]
            accept_video(media, self.root, token)
            self.assertEqual(len(list((self.root/"inbox").glob("*.mp4"))), 1)
            self.assertEqual(next((self.root/"inbox").glob("*.mp4")).read_bytes(), b"data")
            self.assertIn("api.telegram.org/file/bot", opener.return_value.open.call_args.args[0])
        with patch("research_lab.video.telegram_upload.build_opener") as opener:
            opener.return_value.open.return_value = io.BytesIO(b'{"ok":true,"result":{"file_path":"../secret","file_size":4}}')
            with self.assertRaises(ValueError):
                accept_video({**media,"file_unique_id":"new-id"}, self.root, token)
            self.assertEqual(opener.return_value.open.call_count, 1)


if __name__ == "__main__":
    unittest.main()
