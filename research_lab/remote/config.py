from dataclasses import dataclass, field
from ipaddress import ip_address, ip_network
from pathlib import Path
import os
import re

TAILNETS = (ip_network("100.64.0.0/10"), ip_network("fd7a:115c:a1e0::/48"))


def validate_bind(host: str) -> str:
    address = ip_address(host)
    if not (address.is_loopback or any(address in net for net in TAILNETS)):
        raise ValueError("bind must be loopback or a numeric Tailscale address")
    return host


def read_tokens(path: Path) -> tuple[str, ...]:
    # A separate random token per authorized device permits revocation by removing a line.
    if path.stat().st_mode & 0o077:
        raise ValueError("token file must have mode 0600")
    tokens = tuple(line.strip() for line in path.read_text().splitlines() if line.strip())
    if not 1 <= len(tokens) <= 32 or any(not re.fullmatch(r"[A-Za-z0-9_-]{32,256}", t) for t in tokens):
        raise ValueError("token file requires 1–32 random URL-safe tokens (32–256 chars)")
    return tokens


@dataclass(frozen=True)
class Config:
    data_dir: Path
    tokens: tuple[str, ...] = field(repr=False)
    checkpoint_every: int = 20
    evaluation_games: int = 100
    min_free_ram_mb: int = 256
    inference_grace_seconds: float = 1.0
    max_inference: int = 2
    max_websockets: int = 4
    max_temp_c: float = 85.0

    def __post_init__(self):
        if (not 1 <= len(self.tokens) <= 32 or any(not re.fullmatch(r"[A-Za-z0-9_-]{32,256}", t) for t in self.tokens)
                or not 1 <= self.checkpoint_every <= 1000 or not 1 <= self.evaluation_games <= 1000
                or self.min_free_ram_mb < 0 or not 0 <= self.inference_grace_seconds <= 30
                or not 1 <= self.max_inference <= 4 or not 1 <= self.max_websockets <= 8
                or not 40 <= self.max_temp_c <= 110):
            raise ValueError("invalid server configuration")

    @classmethod
    def from_env(cls, data_dir: Path, token_file: Path) -> "Config":
        return cls(data_dir, read_tokens(token_file),
                   min_free_ram_mb=int(os.environ.get("TFT_MIN_FREE_RAM_MB", "256")),
                   max_temp_c=float(os.environ.get("TFT_MAX_TEMP_C", "85")))
