"""Local, foreground-only round orchestration. No database writes or private engine calls."""
from concurrent.futures import ThreadPoolExecutor
from time import monotonic, sleep


def _selection(chart):
    if not isinstance(chart, dict) or chart.get("mode") not in ("classic", "papa"):
        raise ValueError("Expected a local classic or papa chart")
    if not isinstance(chart.get("id"), str) or not chart["id"].strip():
        raise ValueError("Chart id is required")
    selection = {"mode": chart["mode"], "id": chart["id"]}
    if "keys" in chart:
        if chart["mode"] != "classic" or type(chart["keys"]) is not int or chart["keys"] not in (4, 5, 6):
            raise ValueError("keys must be 4, 5 or 6 for Classic only")
        selection["keys"] = chart["keys"]
    return selection


def _charts(client, params, verify):
    charts = params.get("charts")
    if verify and charts is None:
        charts = [dict(mode="classic", keys=k, id=c["id"]) for k in (4, 5, 6)
                  for c in client.call("classic.catalog", {"keys": k})]
        charts += [dict(mode="papa", id=c["id"]) for c in client.call("papa.catalog")]
        return charts
    if not isinstance(charts, list) or not 1 <= len(charts) <= 256:
        raise ValueError("Expected 1..256 explicit local charts")
    return [_selection(c) for c in charts]


def _detail(client, selection):
    detail = client.call(selection["mode"] + ".detail", {"id": selection["id"]})
    if "keys" in selection and detail["keys"] != selection["keys"]:
        raise ValueError("Chart key count mismatch")
    if not detail.get("available", True):
        raise ValueError("Chart unavailable")
    return {key: detail[key] for key in ("revision", "noteCount", "durationUs", "notes",
                                         "seconds", "judgements", "history") if key in detail}


def _run(client, selection, timeout, sample_ms, pause, row, cancelled):
    start = monotonic()
    deadline = start + timeout
    mode = selection["mode"]
    classic = mode == "classic"
    trace = row["phases"] = []
    round_id = None

    def check_time():
        if cancelled and cancelled():
            raise InterruptedError("Play cancelled")
        if monotonic() >= deadline:
            raise TimeoutError("Round deadline reached. Inspect scene.state before taking further action")

    def action(name):
        check_time()
        client.call("scene.roundAction", {"action": name})

    def wait(*phases):
        while True:
            check_time()
            state = client.call("scene.state")
            phase = state.get("phase")
            if phase and (not trace or trace[-1] != phase):
                trace.append(phase)
            if not state.get("foreground") or state.get("mode") in ("online", "pk"):
                raise RuntimeError("Local game lost focus or changed mode")
            if phase in ("error", "failed") or state.get("recordState") == "save-failed":
                raise RuntimeError("Game reported " + str(state))
            if round_id is not None and state.get("roundId") not in (None, round_id):
                raise RuntimeError("Round identity changed")
            if state.get("mode") == mode and phase in phases:
                if phase != "catalog" and state.get("chartId") != selection["id"]:
                    raise RuntimeError("Chart identity changed")
                if phase != "result" or state.get("recordState") != "saving":
                    return state
            sleep(.10)

    row["before"] = _detail(client, selection)
    check_time()
    client.call("scene.selectChart", selection)
    wait("detail")
    action("start" if classic else "autoStart")
    entry = wait("items")
    round_id = entry.get("roundId")
    action("confirm")
    playing = wait("playing")
    round_id = playing["roundId"]
    row["roundId"] = round_id
    if not classic and not playing.get("automatic"):
        raise RuntimeError("PaPa automatic input was not enabled")
    if pause:
        action("pause")
        wait("paused")
        action("resume")
        wait("playing")
    replay = row["input"] = {"driver": "touch" if classic else "papaAuto"}
    with ThreadPoolExecutor(max_workers=1) as pool:
        sample = pool.submit(client.call, "performance.sample", {"durationMs": sample_ms}) if sample_ms else None
        if classic:
            while True:
                check_time()
                piece = client.call("classic.drive", {"roundId": round_id, "id": selection["id"]})
                if not piece["playing"]:
                    break
                for key in ("contacts", "events", "skipped", "truncated"):
                    replay[key] = replay.get(key, 0) + piece.get(key, 0)
                replay["maxPointers"] = max(replay.get("maxPointers", 0), piece.get("maxPointers", 0))
                if not piece["contacts"]:
                    sleep(.10)
        result = wait("result")
        row["result"] = result
        if sample:
            try:
                row["performance"] = sample.result()
            except (OSError, RuntimeError, ValueError) as exc:
                row["performanceError"] = str(exc)
    action("return")
    wait("catalog")
    row["after"] = _detail(client, selection)
    row["elapsedMs"] = round((monotonic() - start) * 1000)
    delta = row["after"]["history"]["runs"] - row["before"]["history"]["runs"]
    row["savedRuns"] = delta
    row["completed"] = result.get("outcome") == 0
    if classic:
        replay["complete"] = (replay.get("contacts", 0) == row["before"]["noteCount"]
                              and not replay.get("skipped") and not replay.get("truncated"))
    else:
        replay["complete"] = result.get("automatic") is True
    row["ok"] = (row["completed"] and replay["complete"] and (delta == 1 if classic else delta == 0)
                 and "performanceError" not in row)


def execute(client, method, params, progress=None, cancelled=None):
    """Progress is an optional host-side callback, invoked once per completed attempt."""
    verify = method == "play.verify"
    single = method == "play.run"
    charts = [_selection(params)] if single else _charts(client, params, verify)
    timeout = params.get("timeoutSeconds", 300)
    sample_ms = params.get("sampleMs", 0)
    pause = params.get("pause", False)
    if type(timeout) is not int or not 5 <= timeout <= 1800 or type(pause) is not bool:
        raise ValueError("Expected timeoutSeconds 5..1800 and boolean pause")
    if type(sample_ms) is not int or (sample_ms and not 250 <= sample_ms <= 60000):
        raise ValueError("sampleMs must be 0 or 250..60000")
    rows = []
    for chart in charts:
        if cancelled and cancelled():
            break
        row = dict(chart, ok=False)
        rows.append(row)
        try:
            if verify:
                row["detail"] = _detail(client, chart)
                row["ok"] = True
            else:
                _run(client, chart, timeout, sample_ms, pause, row, cancelled)
        except (RuntimeError, ValueError, OSError, KeyError) as exc:
            row["error"] = str(exc)
        if progress and not (cancelled and cancelled()):
            progress(row)
        # Never retry a write or start a new round after losing the current scene.
        if not verify and ("error" in row or row["savedRuns"] != int(chart["mode"] == "classic")):
            break
    if single:
        return rows[0] if rows else {"ok": False, "error": "Play cancelled"}
    passed = sum(row["ok"] for row in rows)
    return {"requested": len(charts), "attempted": len(rows), "passed": passed,
            "failed": len(rows) - passed, "remaining": len(charts) - len(rows), "results": rows}
