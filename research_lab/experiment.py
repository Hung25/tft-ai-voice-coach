"""Reproducible self-play training and held-out, read-only benchmarks."""
from collections import Counter
from hashlib import sha256
from random import Random
from statistics import mean
from typing import Callable

from . import RULESET
from .arena import Action, Arena, Observation, PLAYER_COUNT
from .policy import QPolicy, heuristic_action, random_action

Selector = Callable[[Observation, tuple[Action, ...], Random], Action]
BASELINES = {"random": random_action, "heuristic": heuristic_action}


def derive_seed(domain: str, seed: int, episode: int, stream: int = 0) -> int:
    raw = f"{RULESET}:{domain}:{seed}:{episode}:{stream}".encode()
    return int.from_bytes(sha256(raw).digest()[:8], "big")


def train_episode(policy: QPolicy) -> None:
    """Four shared-policy seats learn together against two fixed policies each."""
    episode, seed = policy.episodes, policy.seed
    arena = Arena(derive_seed("train", seed, episode))
    rng = Random(derive_seed("train", seed, episode, 1))
    seats = list(range(PLAYER_COUNT))
    rng.shuffle(seats)
    learners = set(seats[:4])
    random_seats = set(seats[4:6])
    epsilon = max(0.08, 0.7 / (1.0 + episode / 800.0))
    while not arena.done:
        observations = {i: arena.observe(i) for i in arena.active}
        actions = {}
        for i, obs in observations.items():
            legal = arena.legal(i)
            if i in learners:
                actions[i] = policy.choose(obs, legal, rng, epsilon)
            else:
                selector = random_action if i in random_seats else heuristic_action
                actions[i] = selector(obs, legal, rng)
        ranks = arena.step(actions)
        for i in sorted(learners.intersection(observations)):
            rank = ranks.get(i)
            policy.learn(observations[i], actions[i], rank,
                         None if rank is not None else arena.observe(i), arena.legal(i))
    policy.episodes += 1


def train(policy: QPolicy, episodes: int) -> None:
    if episodes < 0:
        raise ValueError("episodes must not be negative")
    for _ in range(episodes):
        train_episode(policy)


def _benchmark_game(selector: Selector, seed: int, episode: int, trace: list[dict] | None = None) -> int:
    arena = Arena(derive_seed("evaluation", seed, episode))
    lineup = list(range(PLAYER_COUNT))
    Random(derive_seed("evaluation", seed, episode, 1)).shuffle(lineup)
    subject, *opponents = lineup
    heuristics = set(opponents[:4])
    rngs = [Random(derive_seed("evaluation", seed, episode, 10 + i))
            for i in range(PLAYER_COUNT)]
    while not arena.done:
        actions = {}
        for i in arena.active:
            choose = selector if i == subject else (
                heuristic_action if i in heuristics else random_action)
            actions[i] = choose(arena.observe(i), arena.legal(i), rngs[i])
        if trace is not None:
            event = {
                "round": arena.round,
                "actions": {str(i): action.name for i, action in actions.items()},
                "subject": subject,
                "observation": vars(arena.observe(subject)) if subject in actions else None,
                "legal": [a.name for a in arena.legal(subject)],
            }
        ranks = arena.step(actions)
        if trace is not None:
            event["finalized_ranks"] = ranks
            event["after"] = [
                {"seat": i, "hp": p.hp, "credits": p.credits, "power": p.power, "rank": p.rank}
                for i, p in enumerate(arena.players)
            ]
            trace.append(event)
    rank = arena.players[subject].rank
    assert rank is not None
    return rank


def _metrics(ranks: list[int]) -> dict:
    counts = Counter(ranks)
    return {
        "games": len(ranks),
        "mean_placement": round(mean(ranks), 4),
        "top4_rate": round(sum(r <= 4 for r in ranks) / len(ranks), 4),
        "win_rate": round(counts[1] / len(ranks), 4),
        "placements": [counts[i] for i in range(1, PLAYER_COUNT + 1)],
    }


def evaluate(policy: QPolicy, games: int, seed: int) -> dict:
    if games <= 0:
        raise ValueError("games must be positive")
    selectors = {"learned": policy.choose, **BASELINES}
    return {
        "ruleset": RULESET,
        "training_episodes": policy.episodes,
        "training_seed": policy.seed,
        "evaluation_seed": seed,
        "opponents": {"heuristic": 4, "random": 3},
        "results": {
            name: _metrics([_benchmark_game(selector, seed, i) for i in range(games)])
            for name, selector in selectors.items()
        },
    }


def replay(policy: QPolicy, seed: int, episode: int = 0) -> dict:
    if episode < 0:
        raise ValueError("episode must be nonnegative")
    trace: list[dict] = []
    rank = _benchmark_game(policy.choose, seed, episode, trace)
    return {
        "ruleset": RULESET,
        "training_episodes": policy.episodes,
        "training_seed": policy.seed,
        "evaluation_seed": seed,
        "episode": episode,
        "placement": rank,
        "rounds": trace,
    }
