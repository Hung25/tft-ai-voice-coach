"""Original, deliberately abstract multiplayer strategy experiment.

No game assets, game-client access, or external data are used.
"""
from dataclasses import dataclass
from enum import IntEnum
from random import Random
from statistics import median

PLAYER_COUNT = 8
MAX_ROUNDS = 18
MAX_CAPACITY = 6


class Action(IntEnum):
    SAVE = 0
    RECRUIT = 1
    IMPROVE = 2
    EXPAND = 3


@dataclass
class Player:
    hp: int = 48
    credits: int = 8
    units: int = 1
    capacity: int = 2
    strength: int = 3
    offer: int = 3
    rank: int | None = None

    @property
    def power(self) -> int:
        return self.strength + 2 * self.units


@dataclass(frozen=True)
class Observation:
    round: int
    hp: int
    credits: int
    units: int
    capacity: int
    power: int
    offer: int
    relative_power: float
    alive: int

    def bucket(self) -> tuple[int, ...]:
        return (
            min(2, (self.round - 1) // 6),
            0 if self.hp <= 12 else 1 if self.hp <= 28 else 2,
            min(3, self.credits // 5),
            min(3, self.capacity - 2),
            min(2, self.capacity - self.units),
            0 if self.relative_power < -3 else 2 if self.relative_power > 3 else 1,
            self.offer - 2,
            0 if self.alive <= 4 else 1,
        )


class Arena:
    """One decision per living player per round; simultaneous choices."""

    def __init__(self, seed: int):
        self.rng = Random(seed)
        self.round = 1
        self.players = [Player(offer=self.rng.randint(2, 5)) for _ in range(PLAYER_COUNT)]
        self._next_rank = PLAYER_COUNT

    @property
    def active(self) -> list[int]:
        return [i for i, p in enumerate(self.players) if p.rank is None]

    @property
    def done(self) -> bool:
        return not self.active

    def observe(self, seat: int) -> Observation:
        p = self.players[seat]
        if p.rank is not None:
            raise ValueError("eliminated seat")
        active = self.active
        center = median(self.players[i].power for i in active)
        return Observation(self.round, p.hp, p.credits, p.units, p.capacity,
                           p.power, p.offer, p.power - center, len(active))

    def legal(self, seat: int) -> tuple[Action, ...]:
        p = self.players[seat]
        if p.rank is not None:
            return ()
        actions = [Action.SAVE]
        if p.credits >= 4 and p.units < p.capacity:
            actions.append(Action.RECRUIT)
        if p.credits >= 5:
            actions.append(Action.IMPROVE)
        if p.credits >= 7 and p.capacity < MAX_CAPACITY:
            actions.append(Action.EXPAND)
        return tuple(actions)

    def _apply(self, seat: int, action: Action) -> None:
        p = self.players[seat]
        if action == Action.RECRUIT:
            p.credits -= 4
            p.units += 1
            p.strength += p.offer
        elif action == Action.IMPROVE:
            p.credits -= 5
            p.strength += 2 + (p.units >= 4)
        elif action == Action.EXPAND:
            p.credits -= 7
            p.capacity += 1
        elif action == Action.SAVE:
            p.credits += 1

    def _rank(self, seats: list[int]) -> None:
        # Random tie-breaking is independent of seat order.
        keys = {i: (self.players[i].hp, self.players[i].power, self.rng.random())
                for i in seats}
        for i in sorted(seats, key=keys.__getitem__):
            self.players[i].rank = self._next_rank
            self._next_rank -= 1

    def step(self, actions: dict[int, Action]) -> dict[int, int]:
        """Apply a complete legal joint action; return newly finalized ranks."""
        active = self.active
        if not active:
            raise ValueError("arena already finished")
        if set(actions) != set(active):
            raise ValueError("provide exactly one action per active seat")
        for seat in active:
            if not isinstance(actions[seat], Action) or actions[seat] not in self.legal(seat):
                raise ValueError(f"illegal action for seat {seat}")
        for seat in active:
            self._apply(seat, actions[seat])

        pairing = active.copy()
        self.rng.shuffle(pairing)
        for a, b in zip(pairing[::2], pairing[1::2]):
            score_a = self.players[a].power + self.rng.randint(-3, 3)
            score_b = self.players[b].power + self.rng.randint(-3, 3)
            if score_a == score_b:
                self.players[a].hp -= 1
                self.players[b].hp -= 1
            else:
                loser = b if score_a > score_b else a
                self.players[loser].hp -= 2 + self.round // 5 + min(7, abs(score_a - score_b) // 3)

        eliminated = [i for i in active if self.players[i].hp <= 0]
        self._rank(eliminated)
        remaining = self.active
        if len(remaining) <= 1 or self.round >= MAX_ROUNDS:
            self._rank(remaining)
        else:
            for i in remaining:
                p = self.players[i]
                p.credits += 4 + min(3, p.credits // 6)
                p.offer = self.rng.randint(2, 5)
            self.round += 1

        return {i: self.players[i].rank for i in active if self.players[i].rank is not None}
