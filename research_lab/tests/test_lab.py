import contextlib
import copy
import io
import json
from pathlib import Path
import tempfile
import threading
import unittest
from urllib.error import HTTPError
from urllib.request import urlopen

from research_lab.__main__ import main
from research_lab.arena import Action, Arena, MAX_ROUNDS, PLAYER_COUNT
from research_lab.checkpoint import load_policy, save_policy
from research_lab.experiment import evaluate, replay, train
from research_lab.policy import QPolicy
from research_lab.server import make_server


class ArenaTests(unittest.TestCase):
    def test_complete_match_deterministic(self):
        for seed in range(20):
            first, second = Arena(seed), Arena(seed)
            for _ in range(MAX_ROUNDS):
                if first.done:
                    break
                for game in (first, second):
                    game.step({i: max(game.legal(i)) for i in game.active})
                    for p in game.players:
                        self.assertGreaterEqual(p.credits, 0)
                        self.assertLessEqual(p.units, p.capacity)
                self.assertEqual(first.players, second.players)
            self.assertTrue(first.done)
            self.assertEqual(sorted(p.rank for p in first.players), list(range(1, PLAYER_COUNT + 1)))

    def test_illegal_action_rejected_without_partial_mutation(self):
        game = Arena(1)
        before = copy.deepcopy(game.players)
        actions = {i: Action.SAVE for i in game.active}
        actions[7] = 99
        with self.assertRaises(ValueError):
            game.step(actions)
        self.assertEqual(game.players, before)
        self.assertEqual(game.round, 1)
        with self.assertRaises(ValueError):
            game.step({0: Action.SAVE})
        self.assertEqual(game.players, before)

    def test_action_mask_tracks_capacity_and_credits(self):
        game = Arena(2)
        self.assertIn(Action.RECRUIT, game.legal(0))
        game.step({i: Action.RECRUIT for i in game.active})
        self.assertNotIn(Action.RECRUIT, game.legal(0))
        game.players[0].credits = 0
        self.assertEqual(game.legal(0), (Action.SAVE,))

    def test_terminal_arena_rejects_more_actions(self):
        game = Arena(42)
        while not game.done:
            game.step({i: Action.SAVE for i in game.active})
        with self.assertRaises(ValueError):
            game.step({})


class LearningTests(unittest.TestCase):
    def test_terminal_reward_updates(self):
        obs = Arena(7).observe(0)
        good, bad = QPolicy(), QPolicy()
        good.learn(obs, Action.SAVE, 1, None, ())
        bad.learn(obs, Action.SAVE, 8, None, ())
        self.assertGreater(good.table[obs.bucket()][Action.SAVE], 0)
        self.assertLess(bad.table[obs.bucket()][Action.SAVE], 0)

    def test_training_is_reproducible_and_nonzero(self):
        a, b = QPolicy(seed=7), QPolicy(seed=7)
        train(a, 30)
        train(b, 30)
        self.assertEqual(a, b)
        self.assertEqual(a.episodes, 30)
        self.assertTrue(any(v != 0 for row in a.table.values() for v in row))

    def test_checkpoint_resume_matches_uninterrupted_training(self):
        a, b = QPolicy(seed=11), QPolicy(seed=11)
        train(a, 45)
        train(b, 20)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "model.json"
            save_policy(path, b)
            resumed = load_policy(path)
            train(resumed, 25)
            self.assertEqual(a, resumed)
            self.assertEqual(list(Path(folder).iterdir()), [path])

    def test_checkpoint_rejects_invalid_fields(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "model.json"
            policy = QPolicy()
            train(policy, 2)
            save_policy(path, policy)
            data = json.loads(path.read_text())
            for key, value in (("ruleset", "other"), ("episodes", -1), ("table", [[[], []]])):
                broken = {**data, key: value}
                path.write_text(json.dumps(broken))
                with self.assertRaises(ValueError):
                    load_policy(path)

    def test_trace_replays_same_actions_and_rank(self):
        policy = QPolicy(seed=6)
        train(policy, 5)
        before = copy.deepcopy(policy)
        trace = replay(policy, 11, 4)
        self.assertEqual(trace, replay(policy, 11, 4))
        self.assertEqual(policy, before)
        subject = trace["rounds"][0]["subject"]
        ranks = {}
        for event in trace["rounds"]:
            ranks.update(event["finalized_ranks"])
            if event["observation"] is not None:
                self.assertIn(event["actions"][str(subject)], event["legal"])
        self.assertEqual(sorted(ranks.values()), list(range(1, PLAYER_COUNT + 1)))
        self.assertEqual(trace["placement"], ranks[subject])

    def test_evaluation_does_not_learn_and_reports_all_placements(self):
        p = QPolicy(seed=3)
        train(p, 8)
        before = copy.deepcopy(p)
        a = evaluate(p, 20, 90)
        self.assertEqual(a, evaluate(p, 20, 90))
        self.assertEqual(p, before)
        for result in a["results"].values():
            self.assertEqual(sum(result["placements"]), 20)
            self.assertAlmostEqual(result["top4_rate"], sum(result["placements"][:4]) / 20)
            self.assertTrue(1 <= result["mean_placement"] <= 8)


class IntegrationTests(unittest.TestCase):
    def test_cli_create_resume_evaluate_and_prevent_overwrite(self):
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            model, report = Path(folder) / "model.json", Path(folder) / "report.json"
            opts = ["--model", str(model)]
            self.assertEqual(main(["train", "--episodes", "3", *opts]), 0)
            self.assertEqual(main(["train", "--episodes", "2", *opts]), 1)
            self.assertEqual(main(["train", "--resume", "--episodes", "2", "--seed", "10", *opts]), 1)
            self.assertEqual(main(["train", "--resume", "--episodes", "2", *opts]), 0)
            self.assertEqual(load_policy(model).episodes, 5)
            self.assertEqual(main(["evaluate", "--games", "3", "--report", str(report), *opts]), 0)
            self.assertEqual(main(["evaluate", "--games", "3", "--report", str(model), *opts]), 1)
            self.assertEqual(load_policy(model).episodes, 5)
            self.assertEqual(json.loads(report.read_text())["training_episodes"], 5)
            self.assertEqual(main(["status", *opts]), 0)

    def test_local_monitor(self):
        with tempfile.TemporaryDirectory() as folder:
            model, report = Path(folder) / "model.json", Path(folder) / "report.json"
            policy = QPolicy()
            train(policy, 2)
            save_policy(model, policy)
            report.write_text(json.dumps(evaluate(policy, 2, 9)))
            with make_server(model, report, 0) as server:
                self.assertEqual(server.server_address[0], "127.0.0.1")
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                base = f"http://127.0.0.1:{server.server_port}"
                try:
                    for endpoint in ("/health", "/status", "/report"):
                        with urlopen(base + endpoint, timeout=3) as response:
                            self.assertEqual(response.status, 200)
                            body = json.load(response)
                        if endpoint == "/status":
                            self.assertEqual(body["episodes"], 2)
                    for endpoint in ("/anything", "/../model.json"):
                        with self.assertRaises(HTTPError) as error:
                            urlopen(base + endpoint, timeout=3)
                        self.assertEqual(error.exception.code, 404)
                    report.unlink()
                    with self.assertRaises(HTTPError) as error:
                        urlopen(base + "/report", timeout=3)
                    self.assertEqual(error.exception.code, 404)
                finally:
                    server.shutdown()
                    thread.join(timeout=3)


if __name__ == "__main__":
    unittest.main()
