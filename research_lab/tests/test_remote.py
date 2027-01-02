import json
import os
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import Mock, patch

from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from research_lab.checkpoint import atomic_json, load_policy
from research_lab.experiment import replay
from research_lab.policy import QPolicy
from research_lab.remote.api import make_app
from research_lab.remote.config import Config, read_tokens, validate_bind
from research_lab.remote.offline import learn_replay
from research_lab.remote.import_model import register_model
from research_lab.remote.telegram_bridge import handle_update, handle_from_env, LocalApi
from research_lab.remote.worker import ResearchWorker

TOKEN = "a" * 48
HEADERS = {"Authorization": f"Bearer {TOKEN}"}
STATE = {
    "round": 3, "hp": 40, "credits": 8, "units": 2,
    "capacity": 3, "power": 10, "offer": 4, "relative_power": 0.0, "alive": 8,
}


def wait_until(predicate, seconds=5):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.015)
    raise AssertionError("condition timed out")


class RemoteTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.root = Path(self.folder.name)
        self.config = Config(self.root, (TOKEN,), checkpoint_every=3,
                             evaluation_games=3, min_free_ram_mb=0,
                             inference_grace_seconds=.5, max_temp_c=110)

    def test_authentication_and_body_limits(self):
        with TestClient(make_app(self.config)) as client:
            for path in ("health", "status", "models", "logs", "history", "inferences"):
                self.assertEqual(client.get("/v1/" + path).status_code, 401)
                self.assertEqual(client.get("/v1/" + path, headers=HEADERS).status_code, 200)
            self.assertEqual(client.get("/v1/status", headers={"Authorization": "Bearer wrong"}).status_code, 401)
            self.assertEqual(client.post("/v1/training/start", json={"episodes": 10}).status_code, 401)
            self.assertEqual(client.post("/v1/infer", content=b"x"*20000, headers=HEADERS).status_code, 413)
            self.assertEqual(client.get("/docs").status_code, 404)
            with self.assertRaises(WebSocketDisconnect):
                with client.websocket_connect("/v1/ws"):
                    pass

    def test_inference_validation_and_historical_log(self):
        with TestClient(make_app(self.config)) as client:
            response = client.post("/v1/infer", headers=HEADERS, json={"state": STATE, "seed": 7})
            self.assertEqual(response.status_code, 200)
            data = response.json()
            self.assertIn(data["action"], data["legal_actions"])
            self.assertEqual(data["source"], "heuristic-fallback")
            depleted = {**STATE, "credits": 0}
            result = client.post("/v1/infer", headers=HEADERS, json={"state": depleted}).json()
            self.assertEqual(result["action"], "SAVE")
            for bad in ({**STATE, "units": 6}, {**STATE, "round": "3"}, {**STATE, "extra": "no"}):
                self.assertEqual(client.post("/v1/infer", headers=HEADERS, json={"state": bad}).status_code, 422)
            logged = client.get("/v1/inferences", headers=HEADERS).json()["inferences"]
            self.assertEqual(len(logged), 2)
            self.assertNotIn(TOKEN, json.dumps(logged))

    def test_training_completion_snapshot_and_activate(self):
        with TestClient(make_app(self.config)) as client:
            r = client.post("/v1/training/start", headers=HEADERS, json={"episodes": 9})
            self.assertEqual(r.status_code, 200)
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["state"] == "completed")
            status = client.get("/v1/status", headers=HEADERS).json()
            self.assertEqual(status["training"]["checkpoint_episodes"], 9)
            self.assertEqual(status["model"]["episodes"], 9)
            models = client.get("/v1/models", headers=HEADERS).json()["models"]
            snapshot = next(m["id"] for m in models if m["id"] != "latest")
            self.assertEqual(client.post(f"/v1/models/{snapshot}/activate", headers=HEADERS).status_code, 200)
            self.assertEqual(client.get("/v1/status", headers=HEADERS).json()["model"]["id"], snapshot)
            self.assertEqual(client.post("/v1/models/not-a-model/activate", headers=HEADERS).status_code, 404)
            history = client.get("/v1/history", headers=HEADERS).json()["experiments"]
            self.assertEqual(history[0]["model_id"], snapshot)
            self.assertEqual(history[0]["results"]["learned"]["games"], 3)
        with TestClient(make_app(self.config)) as client:
            self.assertEqual(client.get("/v1/status", headers=HEADERS).json()["model"]["id"], snapshot)

    def test_pause_resume_stop_and_priority(self):
        with TestClient(make_app(self.config)) as client:
            start = client.post("/v1/training/start", headers=HEADERS, json={"episodes": 10000})
            self.assertEqual(start.status_code, 200)
            self.assertEqual(client.post("/v1/training/start", headers=HEADERS, json={"episodes": 1}).status_code, 409)
            client.post("/v1/infer", headers=HEADERS, json={"state": STATE})
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["phase"] == "waiting_inference")
            client.post("/v1/training/pause", headers=HEADERS)
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["state"] == "paused")
            before = client.get("/v1/status", headers=HEADERS).json()["training"]
            time.sleep(.06)
            after = client.get("/v1/status", headers=HEADERS).json()["training"]
            self.assertEqual(before["checkpoint_episodes"], before["episodes"])
            self.assertEqual(before["episodes"], after["episodes"])
            self.assertEqual(client.post("/v1/training/resume", headers=HEADERS).status_code, 200)
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["episodes"] > before["episodes"])
            self.assertEqual(client.post("/v1/training/stop", headers=HEADERS).status_code, 200)
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["state"] == "stopped")

    def test_restart_restores_running_job(self):
        first = ResearchWorker(self.config)
        try:
            first.start(30, 2029)
            wait_until(lambda: first.status()["training"]["checkpoint_episodes"] >= 3)
        finally:
            first.close()
        old = load_policy(self.root / "policy.json").episodes
        self.assertGreaterEqual(old, 3)
        second = ResearchWorker(self.config)
        try:
            wait_until(lambda: second.status()["training"]["state"] == "completed")
            self.assertEqual(second.status()["training"]["episodes"], 30)
            self.assertEqual(len(second.history.experiments(5)), 1)
        finally:
            second.close()

    def test_websocket_disconnect_and_reconnect_with_current_status(self):
        with TestClient(make_app(self.config)) as client:
            with client.websocket_connect("/v1/ws", headers=HEADERS) as ws:
                self.assertEqual(ws.receive_json()["type"], "status")
            client.post("/v1/training/start", headers=HEADERS, json={"episodes": 6})
            wait_until(lambda: client.get("/v1/status", headers=HEADERS).json()["training"]["state"] == "completed")
            with client.websocket_connect("/v1/ws", headers=HEADERS) as ws:
                self.assertEqual(ws.receive_json()["data"]["model"]["episodes"], 6)

    def test_single_data_directory_owner(self):
        first = ResearchWorker(self.config)
        try:
            with self.assertRaises(RuntimeError):
                ResearchWorker(self.config)
        finally:
            first.close()

    def test_private_bind_and_token_permissions(self):
        for bind in ("127.0.0.1", "::1", "100.64.0.1", "fd7a:115c:a1e0::1"):
            self.assertEqual(validate_bind(bind), bind)
        for bind in ("0.0.0.0", "192.168.1.1", "8.8.8.8", "::"):
            with self.assertRaises(ValueError):
                validate_bind(bind)
        path = self.root / "tokens"
        path.write_text(TOKEN + "\n")
        path.chmod(0o644)
        with self.assertRaises(ValueError):
            read_tokens(path)
        path.chmod(0o600)
        self.assertEqual(read_tokens(path), (TOKEN,))

    def test_offline_history_learning_from_original_replay(self):
        p = QPolicy()
        trace = replay(p, 2027)
        path = self.root / "replay.json"
        atomic_json(path, trace)
        updates = learn_replay(p, path, 10)
        self.assertGreater(updates, 0)
        self.assertTrue(any(v != 0 for row in p.table.values() for v in row))
        self.assertEqual(p.episodes, 0)
        before = p.table.copy()
        trace["placement"] = 99
        atomic_json(path, trace)
        with self.assertRaises(ValueError):
            learn_replay(p, path, 1)
        self.assertEqual(p.table, before)

    def test_register_offline_model_requires_stopped_worker(self):
        from research_lab.checkpoint import save_policy
        source = self.root / "offline.json"
        save_policy(source, QPolicy(seed=73))
        worker = ResearchWorker(self.config)
        try:
            with self.assertRaises(ValueError):
                register_model(source, self.root)
        finally:
            worker.close()
        model_id = register_model(source, self.root)
        worker = ResearchWorker(self.config)
        try:
            self.assertIn(model_id, [item["id"] for item in worker.models()])
            worker.activate(model_id)
            self.assertEqual(worker.status()["model"]["id"], model_id)
        finally:
            worker.close()

    def test_telegram_update_requires_opt_in_and_exact_authorized_command(self):
        update = {"message": {"chat": {"id": 42, "type": "private"}, "from": {"id": 9},
                              "text": "/research_update"}}
        env = {"TFT_TELEGRAM_CHAT_ID": "42", "TFT_TELEGRAM_USER_ID": "9",
               "TFT_RESEARCH_UPDATE_REPO": str(self.root), "TFT_RESEARCH_ALLOW_UPDATE": "0"}
        with patch.dict(os.environ, env), patch("research_lab.remote.telegram_update.start_update") as launch:
            self.assertIn("chưa được bật", handle_from_env(update))
            launch.assert_not_called()
            os.environ["TFT_RESEARCH_ALLOW_UPDATE"] = "1"
            update["message"]["from"]["id"] = 99
            self.assertIsNone(handle_from_env(update))
            launch.assert_not_called()
            update["message"]["from"]["id"] = 9
            update["message"]["text"] = "/research_update ; anything"
            handle_from_env(update)
            launch.assert_not_called()
            update["message"]["text"] = "/research_update"
            launch.return_value = "started"
            self.assertEqual(handle_from_env(update), "started")
            launch.assert_called_once_with(self.root)

    def test_telegram_allowlist_and_fixed_commands(self):
        client = Mock(spec=LocalApi)
        client.call.return_value = {"id": "job", "target_episodes": 4}
        message = {"message": {"chat": {"id": 42, "type": "private"}, "from": {"id": 9},
                               "text": "/research_train 4"}}
        self.assertIsNone(handle_update(message, allowed_chat_id=42, allowed_user_id=8, client=client))
        client.call.assert_not_called()
        reply = handle_update(message, allowed_chat_id=42, allowed_user_id=9, client=client)
        self.assertIn("job", reply)
        client.call.assert_called_once_with("training/start", {"episodes": 4})
        client.reset_mock()
        message["message"]["text"] = "/research_train 4; rm -rf /"
        handle_update(message, allowed_chat_id=42, allowed_user_id=9, client=client)
        client.call.assert_not_called()
        with self.assertRaises(ValueError):
            LocalApi("http://8.8.8.8:8766", TOKEN)


if __name__ == "__main__":
    unittest.main()
