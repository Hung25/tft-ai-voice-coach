"""Run the backend; bind only loopback or Tailscale IP, never wildcard/public."""
import argparse
from pathlib import Path
import os

from .config import Config, validate_bind


def main():
    parser = argparse.ArgumentParser(description="Private research AI server")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--data-dir", type=Path, default=Path.home() / ".local/share/tft-research")
    parser.add_argument("--token-file", type=Path, default=Path.home() / ".config/tft-research/tokens")
    parser.add_argument("--cert", type=Path, help="TLS certificate PEM; optional with Tailscale Serve")
    parser.add_argument("--key", type=Path, help="TLS private key PEM")
    args = parser.parse_args()
    try:
        host = validate_bind(args.host)
        if not 1024 <= args.port <= 65535:
            raise ValueError("port must be between 1024 and 65535")
        if bool(args.cert) != bool(args.key):
            raise ValueError("provide both TLS cert and key")
        # A directly reachable Tailnet socket needs TLS as well as VPN authentication.
        if host not in {"127.0.0.1", "::1"} and not args.cert:
            raise ValueError("direct Tailnet binding requires TLS; otherwise use loopback + Serve")
        config = Config.from_env(args.data_dir, args.token_file)
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    os.umask(0o077)  # Explicitly keep local data files private even outside the installers.
    # Future numerical model backends inherit conservative CPU defaults.
    for name in ("OMP_NUM_THREADS", "MKL_NUM_THREADS", "OPENBLAS_NUM_THREADS", "NUMEXPR_NUM_THREADS"):
        os.environ.setdefault(name, "1")
    from .api import make_app
    import uvicorn
    uvicorn.run(make_app(config), host=host, port=args.port, workers=1,
                proxy_headers=False, access_log=False, limit_concurrency=24,
                timeout_keep_alive=5, ws_max_size=4096,
                ssl_certfile=str(args.cert) if args.cert else None,
                ssl_keyfile=str(args.key) if args.key else None)


if __name__ == "__main__":
    main()
