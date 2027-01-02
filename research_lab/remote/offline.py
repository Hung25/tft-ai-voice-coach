"""Learn from explicitly provided, complete independent-arena replay files.

Inference logs have no verified reward and are deliberately NOT training labels.
"""
import argparse
import json
from pathlib import Path
from research_lab import RULESET
from research_lab.arena import Action, Observation, MAX_ROUNDS
from research_lab.checkpoint import MAX_BYTES, load_policy, save_policy
from research_lab.policy import QPolicy
from .inference import ResearchState


def learn_replay(policy: QPolicy, path: Path, passes: int) -> int:
    if not 1 <= passes <= 100:
        raise ValueError("passes must be in [1, 100]")
    with path.open("rb") as source:
        raw = source.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("replay exceeds size limit")
    data = json.loads(raw)
    if not isinstance(data, dict) or data.get("ruleset") != RULESET:
        raise ValueError("incompatible replay")
    episodes = data.get("rounds")
    rank = data.get("placement")
    if (type(rank) is not int or not 1 <= rank <= 8 or not isinstance(episodes, list)
            or not 1 <= len(episodes) <= MAX_ROUNDS):
        raise ValueError("invalid placement or round count")
    subject = episodes[0]["subject"]
    if type(subject) is not int or not 0 <= subject < 8:
        raise ValueError("invalid subject")
    transitions = []
    final = None
    for index, event in enumerate(episodes, 1):
        if event["round"] != index or event["subject"] != subject:
            raise ValueError("noncontiguous or mismatched replay")
        if event["observation"] is not None:
            if final is not None:
                raise ValueError("subject already eliminated")
            state = ResearchState.model_validate(event["observation"])
            if state.round != index:
                raise ValueError("observation round mismatch")
            action = Action[event["actions"][str(subject)]]
            legal = state.legal()
            if action not in legal or [a.name for a in legal] != event["legal"]:
                raise ValueError("invalid legal action")
            transitions.append((Observation(**state.model_dump()), action, legal))
        elif final is None:
            raise ValueError("missing pre-terminal observation")
        if str(subject) in event["finalized_ranks"]:
            if final is not None:
                raise ValueError("duplicate rank")
            final = event["finalized_ranks"][str(subject)]
    if final != rank or not transitions:
        raise ValueError("incomplete replay")
    # Validate the entire replay before touching the policy, then propagate rewards backwards.
    for _ in range(passes):
        for index in reversed(range(len(transitions))):
            obs, action, _ = transitions[index]
            if index == len(transitions) - 1:
                policy.learn(obs, action, rank, None, ())
            else:
                next_obs, _, legal = transitions[index + 1]
                policy.learn(obs, action, None, next_obs, legal)
    return len(transitions) * passes


def main():
    parser = argparse.ArgumentParser(description="Offline research replay learning")
    parser.add_argument("--replay", type=Path, required=True)
    parser.add_argument("--base", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--passes", type=int, default=3)
    args = parser.parse_args()
    if args.output.exists():
        parser.error("output already exists; use a new path")
    try:
        policy = load_policy(args.base) if args.base else QPolicy()
        updates = learn_replay(policy, args.replay, args.passes)
        save_policy(args.output, policy)
        print(json.dumps({"updates": updates, "self_play_episodes": policy.episodes,
                          "states": len(policy.table)}))
    except (OSError, ValueError, KeyError, TypeError, IndexError) as exc:
        parser.error(f"invalid replay or checkpoint: {type(exc).__name__}")


if __name__ == "__main__":
    main()
