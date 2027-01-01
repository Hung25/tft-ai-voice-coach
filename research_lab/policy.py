"""Small tabular reinforcement learner and fixed comparison policies."""
from dataclasses import dataclass, field
from random import Random

from .arena import Action, Observation, PLAYER_COUNT

STATE_LIMITS = (3, 3, 4, 4, 3, 3, 4, 2)
ACTION_COUNT = len(Action)
ALPHA = 0.15
GAMMA = 0.98


def random_action(obs: Observation, legal: tuple[Action, ...], rng: Random) -> Action:
    return rng.choice(legal)


def heuristic_action(obs: Observation, legal: tuple[Action, ...], rng: Random) -> Action:
    if Action.RECRUIT in legal and (obs.offer >= 3 or obs.hp <= 16):
        return Action.RECRUIT
    if Action.EXPAND in legal and obs.units == obs.capacity and obs.round < 13 and obs.hp > 14:
        return Action.EXPAND
    if Action.IMPROVE in legal and (obs.relative_power < 0 or obs.credits >= 10 or obs.round >= 13):
        return Action.IMPROVE
    if Action.RECRUIT in legal and obs.credits >= 10:
        return Action.RECRUIT
    return Action.SAVE


@dataclass
class QPolicy:
    table: dict[tuple[int, ...], list[float]] = field(default_factory=dict)
    episodes: int = 0
    seed: int = 42

    def choose(self, obs: Observation, legal: tuple[Action, ...], rng: Random,
               epsilon: float = 0.0) -> Action:
        if epsilon and rng.random() < epsilon:
            return rng.choice(legal)
        values = self.table.get(obs.bucket())
        if values is None:
            return heuristic_action(obs, legal, rng)
        best = max(values[a] for a in legal)
        return rng.choice([a for a in legal if values[a] == best])

    def learn(self, obs: Observation, action: Action, rank: int | None,
              next_obs: Observation | None, legal: tuple[Action, ...]) -> None:
        row = self.table.setdefault(obs.bucket(), [0.0] * ACTION_COUNT)
        if rank is not None:
            # ±1 normalized placement: first +1, last -1.
            target = 1.0 - 2.0 * (rank - 1) / (PLAYER_COUNT - 1)
        else:
            if next_obs is None or not legal:
                raise ValueError("nonterminal transition requires next state and actions")
            future = self.table.get(next_obs.bucket(), [0.0] * ACTION_COUNT)
            target = GAMMA * max(future[a] for a in legal)
        row[action] += ALPHA * (target - row[action])
