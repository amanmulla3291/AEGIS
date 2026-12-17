"""python -m aegis_gateway [--config PATH] [--once]"""
import argparse
import asyncio
import json
import logging
import sys

from .config import ConfigError, load_config


def main() -> int:
    parser = argparse.ArgumentParser(prog="aegis_gateway")
    parser.add_argument("--config", default="/etc/aegis/config.yaml")
    parser.add_argument("--once", action="store_true",
                        help="collect one dashboard, print it as JSON and exit (no server)")
    args = parser.parse_args()

    try:
        cfg = load_config(args.config)
    except ConfigError as exc:
        print(f"aegis-gateway: {exc}", file=sys.stderr)
        return 2

    logging.basicConfig(level=cfg.log_level.upper(),
                        format="%(asctime)s %(levelname)s %(name)s: %(message)s")

    from .app import Dashboard, create_app

    if args.once:
        async def once():
            dash = Dashboard(cfg)
            try:
                await dash.get()           # first pass learns the Slurm node list
                dash.invalidate()
                await asyncio.sleep(1.0)   # give psutil a real CPU sampling window
                return await dash.get()
            finally:
                await dash.netdata.close()
        print(json.dumps(asyncio.run(once()), indent=2))
        return 0

    import uvicorn
    uvicorn.run(create_app(cfg), host=cfg.listen_host, port=cfg.listen_port,
                log_level=cfg.log_level.lower(), proxy_headers=True,
                forwarded_allow_ips="127.0.0.1", access_log=False)
    return 0


if __name__ == "__main__":
    sys.exit(main())
