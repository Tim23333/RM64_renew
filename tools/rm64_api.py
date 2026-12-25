#!/usr/bin/env python3
"""Python SDK and CLI for the running RM64 Android dev build.

    from rm64_api import Client
    game = Client("127.0.0.1:16384", adb="adb", timeout=30)
    print(game.call("classic.catalog", {"keys": 4}))

The deadline includes staging, execution and receipt. A timeout does not
cancel the operation. Check game state before considering another write.
"""

import argparse
import json
import math
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import zipfile


class APIError(RuntimeError):
    """Game rejection, unexpected reply or unavailable ADB transport."""


_PACKAGE = "com.rmengine64.dev"
_ENTER = "[ ! -L cache ] && [ ! -L cache/rm64-api ] && cd cache/rm64-api || exit 1; "


HOST_METHODS = {"play.verify", "play.run", "play.batch", "performance.sample",
                "scene.wait", "scene.activateNamed", "library.charts", "acceptance.run"}


class Client:
    def __init__(self, serial, adb="adb", timeout=30):
        if not isinstance(serial, str) or not serial.strip() or serial.startswith("-"):
            raise ValueError("Specify one device serial")
        if not math.isfinite(timeout) or timeout <= 0:
            raise ValueError("Expected a positive timeout in seconds")
        self._command = (os.fspath(adb), "-s", serial)
        self._timeout = timeout

    def call(self, method, params=None, *, progress=None, cancelled=None):
        """Return a JSON result. Raises APIError, TimeoutError or a local input error."""
        if params is None:
            params = {}
        if not isinstance(params, dict):
            raise ValueError("Expected a JSON object for params")
        if method == "acceptance.run":
            if __package__:
                from .rm64_acceptance import execute
            else:
                from rm64_acceptance import execute
            return execute(self, params, progress, cancelled)
        if method == "performance.sample":
            if __package__:
                from .rm64_performance import sample
            else:
                from rm64_performance import sample
            try:
                return sample(self._command[2], self._command[0], params.get("durationMs", 2000), self._timeout)
            except RuntimeError as exc:
                raise APIError(str(exc)) from exc
        if method in ("play.verify", "play.run", "play.batch"):
            if __package__:
                from .rm64_play import execute
            else:
                from rm64_play import execute
            return execute(self, method, params, progress, cancelled)
        deadline = time.monotonic() + self._timeout
        if method == "scene.wait":
            if not params or set(params) - {"page", "mode", "phase", "chartId", "roundId"}:
                raise ValueError("Specify at least one scene condition")
            while time.monotonic() < deadline:
                state = self._exchange("scene.state", {}, deadline)
                if all(state.get(k) == v for k, v in params.items()):
                    return state
                time.sleep(.12)
            raise TimeoutError("Scene did not match before deadline")
        if method == "scene.activateNamed":
            controls = self._exchange("scene.controls", {}, deadline)["controls"]
            ids = [c["id"] for c in controls if c["name"] == params.get("name")]
            if len(ids) != 1:
                raise APIError("Expected exactly one visible control with that name")
            return self._exchange("scene.activate", {"id": ids[0]}, deadline)
        if method == "library.charts":
            mode, keys = params.get("mode"), params.get("keys")
            query = params.get("q", "").casefold()
            if mode not in (None, "classic", "papa") or (keys is not None and
                    (keys not in (4, 5, 6) or mode == "papa")):
                raise ValueError("Expected classic or papa, keys only for Classic")
            catalogs = [] if mode == "papa" else [("classic", {"keys": k}) for k in ([keys] if keys else (4, 5, 6))]
            if mode != "classic" and keys is None:
                catalogs.append(("papa", {}))
            return [dict(c, mode=m) for m, options in catalogs
                    for c in self._exchange(m + ".catalog", options, deadline)
                    if any(query in c.get(k, "").casefold() for k in ("title", "artist", "id"))]
        return self._exchange(method, params, deadline)

    def _exchange(self, method, params, deadline):
        if not isinstance(method, str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_.]*", method):
            raise ValueError("Expected an API method name")
        if params is None:
            params = {}
        if not isinstance(params, dict):
            raise ValueError("Expected a JSON object for params")
        archive = None
        if method == "library.importZip":
            if set(params) != {"path"}:
                raise ValueError("library.importZip requires only a local ZIP path")
            archive = Path(params["path"])
            if not archive.is_file() or not zipfile.is_zipfile(archive):
                raise ValueError("Expected a local ZIP file")
            params = {}

        key = secrets.token_hex(16)
        data = json.dumps({"id": key, "method": method, "params": params},
                          ensure_ascii=False, allow_nan=False, separators=(",", ":")).encode("utf-8")

        def run(script, *, payload=None, stream=None):
            # adb exec-in/out quote each argument following run-as for Android's
            # shell. Pass sh -c one script argument, with no host shell or user data.
            upload = payload is not None or stream is not None
            mode = "exec-in" if upload else "exec-out"
            command = [*self._command, mode, "run-as", _PACKAGE, "sh", "-c", _ENTER + script]
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError
            try:
                process = subprocess.run(command, stdin=stream, input=payload, capture_output=True,
                                         timeout=remaining)
            except OSError as exc:
                raise APIError(f"Cannot start adb: {exc}") from exc
            if process.returncode:
                message = process.stderr.decode("utf-8", errors="replace").strip()
                raise APIError(message or f"adb failed with exit code {process.returncode}")
            return process.stdout

        def wait_for(script):
            while True:
                reply = run(script)
                if reply != b"WAIT":
                    return reply
                time.sleep(min(0.05, max(0, deadline - time.monotonic())))

        try:
            # adb exec-* does not reliably propagate a remote command's exit
            # code. Check the actual sandbox, then confirm every staged size.
            root = run("pwd").strip()
            if not re.fullmatch(rb"/data/(?:user/[0-9]+|data)/com\.rmengine64\.dev/cache/rm64-api", root):
                raise APIError("Cannot access the dev API via run-as. Start the RM64 dev build first.")
            sizes = {f"{key}.tmp": len(data)}
            if archive is not None:
                with archive.open("rb") as stream:
                    sizes[f"{key}.zip"] = os.fstat(stream.fileno()).st_size
                    run(f"set -C; cat > {key}.zip", stream=stream)
            run(f"set -C; cat > {key}.tmp", payload=data)

            # exec-in can return before the last bytes reach storage. Poll only
            # readiness, never repeat the move that notifies FileObserver.
            ready = " && ".join(
                f'[ -f {name} ] && [ ! -L {name} ] && [ "$(wc -c < {name})" -eq {size} ]'
                for name, size in sizes.items())
            if wait_for(f"if {ready}; then printf READY; else printf WAIT; fi") != b"READY":
                raise APIError("Could not verify staged API files")
            if run(f"mv {key}.tmp {key}.req && printf SENT") != b"SENT":
                raise APIError(f"Publication unconfirmed for {key}. Check game state before retrying.")
            raw = wait_for(f"if [ ! -f {key}.res ]; then printf WAIT; "
                           f"elif [ ! -L {key}.res ]; then cat {key}.res && rm {key}.res && printf DONE; fi")
        except (TimeoutError, subprocess.TimeoutExpired):
            raise TimeoutError(f"{method} ({key}) timed out. Check game state before retrying.") from None

        if not raw.endswith(b"DONE"):
            raise APIError(f"Could not read and remove response {key}")
        try:
            response = json.loads(raw[:-4].decode("utf-8"))
        except ValueError as exc:
            raise APIError(f"Invalid JSON response for {key}") from exc
        if not isinstance(response, dict) or response.get("id") != key:
            raise APIError(f"Response ID mismatch for {key}")
        if response.get("ok") is True and "result" in response:
            return response["result"]
        if response.get("ok") is False and isinstance(response.get("error"), str):
            raise APIError(response["error"])
        raise APIError(f"Invalid response envelope for {key}")


def main(argv=None):
    parser = argparse.ArgumentParser(description="Call a running RM64 dev build. One JSON result per call.",
        formatter_class=argparse.RawDescriptionHelpFormatter, epilog="""Examples:
  python tools/rm64_api.py --serial 127.0.0.1:16384 system.info
  python tools/rm64_api.py --serial 127.0.0.1:16384 classic.catalog '{"keys":4}'
  python tools/rm64_api.py --serial 127.0.0.1:16384 library.importZip --zip ./library.zip

Timeout does not cancel a game action. This tool never automatically resubmits it.""")
    parser.add_argument("--serial", required=True, help="Exact adb device serial")
    parser.add_argument("--adb", default="adb", help="Path to adb")
    parser.add_argument("--timeout", type=float, default=30, help="Deadline per game request in seconds (default 30). play.run and play.batch also accept timeoutSeconds per round.")
    parser.add_argument("method")
    parser.add_argument("params", nargs="?", help="JSON object or '-' for JSON on stdin")
    parser.add_argument("--progress", action="store_true", help="Emit each attempted chart as JSON on stderr")
    parser.add_argument("--zip", type=Path, help="Local archive for library.importZip")
    args = parser.parse_args(argv)
    if args.zip is not None and (args.method != "library.importZip" or args.params is not None):
        parser.error("Use --zip only with library.importZip and no positional params")
    try:
        params = {"path": args.zip} if args.zip is not None else {}
        if args.params is not None:
            params = json.loads(sys.stdin.read() if args.params == "-" else args.params)
            if not isinstance(params, dict):
                raise ValueError("Expected a JSON object for params")
        def emit(row):
            print(json.dumps(row, ensure_ascii=False, allow_nan=False), file=sys.stderr, flush=True)

        client = Client(args.serial, args.adb, args.timeout)
        if args.progress:
            result = client.call(args.method, params, progress=emit)
        else:
            result = client.call(args.method, params)
        print(json.dumps(result, ensure_ascii=False, allow_nan=False))
        return 0
    except (APIError, OSError, ValueError, TypeError) as exc:
        print(f"rm64_api: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
