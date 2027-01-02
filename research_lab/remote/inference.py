"""Bounded, typed research state and CPU-only policy inference."""
from random import Random
from pydantic import BaseModel, ConfigDict, Field, model_validator

from research_lab.arena import Action, Observation, MAX_CAPACITY, MAX_ROUNDS, PLAYER_COUNT
from research_lab.policy import QPolicy


class ResearchState(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, allow_inf_nan=False)
    round: int = Field(ge=1, le=MAX_ROUNDS)
    hp: int = Field(ge=1, le=48)
    credits: int = Field(ge=0, le=1000)
    units: int = Field(ge=1, le=MAX_CAPACITY)
    capacity: int = Field(ge=2, le=MAX_CAPACITY)
    power: int = Field(ge=1, le=1000)
    offer: int = Field(ge=2, le=5)
    relative_power: float = Field(ge=-1000, le=1000)
    alive: int = Field(ge=2, le=PLAYER_COUNT)

    @model_validator(mode="after")
    def capacity_check(self):
        if self.units > self.capacity:
            raise ValueError("units exceeds capacity")
        return self

    def legal(self) -> tuple[Action, ...]:
        actions = [Action.SAVE]
        if self.credits >= 4 and self.units < self.capacity:
            actions.append(Action.RECRUIT)
        if self.credits >= 5:
            actions.append(Action.IMPROVE)
        if self.credits >= 7 and self.capacity < MAX_CAPACITY:
            actions.append(Action.EXPAND)
        return tuple(actions)


def decide(policy: QPolicy, data: ResearchState, seed: int) -> dict:
    obs = Observation(**data.model_dump())
    legal = data.legal()
    action = policy.choose(obs, legal, Random(seed))
    row = policy.table.get(obs.bucket())
    return {
        "action": action.name, "legal_actions": [a.name for a in legal],
        "source": "q-table" if row is not None else "heuristic-fallback",
        "q_values": {a.name: round(row[a], 6) for a in legal} if row is not None else None,
        "episodes": policy.episodes,
    }
