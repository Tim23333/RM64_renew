"""Exercise the foreground RM64 development build through public game API calls."""
from time import monotonic, sleep

if __package__:
    from .rm64_play import execute as play, _selection
else:
    from rm64_play import execute as play, _selection


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class Suite:
    def __init__(self, client, progress, cancelled):
        self.client = client
        self.progress = progress
        self.cancelled = cancelled
        self.rows = []
        self.step = "preflight"
        self.state = {}

    def call(self, method, **args):
        if self.cancelled and self.cancelled():
            raise InterruptedError("Acceptance cancelled")
        return self.client.call(method, args)

    def wait(self, **conditions):
        end = monotonic() + 12
        while True:
            self.state = self.call("scene.state")
            require(self.state.get("foreground"), "Game lost focus")
            if not self.state.get("busy") and all(self.state.get(k) == v for k, v in conditions.items()):
                return self.state
            if monotonic() >= end or self.state.get("phase") in ("error", "failed"):
                raise RuntimeError(f"Expected {conditions}, got {self.state}")
            sleep(.12)

    def record(self, status="passed", **details):
        row = dict(mode=self.step, ok=status == "passed", status=status, **details)
        self.rows.append(row)
        if self.progress and not (self.cancelled and self.cancelled()):
            self.progress(row)

    def check(self, *names, **conditions):
        state = self.wait(**conditions)
        controls = self.call("scene.controls")["controls"]
        visible = {c["name"] for c in controls}
        require(controls and set(names) <= visible, f"Missing controls {sorted(set(names) - visible)}")
        self.record(page=state["page"], phase=state.get("phase"), controls=len(controls))

    def back(self, **conditions):
        self.call("scene.back")
        self.wait(**conditions)

    def open(self, page):
        self.call("scene.open", page=page)

    def guest(self, mode, home, phase, button):
        self.step = mode + ".guest"
        access = self.call(mode + ".state")
        if not access["enabled"] or access["phase"] != "guest":
            self.record("skipped", reason="Requires enabled guest access")
            return
        self.open(mode)
        self.check(button, page=mode, phase=phase)
        self.step = mode + ".back"
        self.back(page=home)

    def navigation(self):
        self.step = "lobby"
        self.check("BtnSetting", "BtnMore", "BtnNotice", page="lobby")
        for name, page, control in (("roles", "roles", "btnBack"), ("announcement", "notice", "btnClose")):
            self.step = name
            self.open(name)
            self.check(control, page=page)
            self.step = name + ".back"
            self.back(page="lobby")
        self.step = "settings.game"
        self.open("settings")
        self.check("stage-layout-action-0", page="settings", phase="game")
        self.step = "settings.panel"
        self.call("scene.activateNamed", name="stage-layout-action-0")
        self.check("StageEditorExit", "StageEditorSave", page="classic-panel")
        self.step = "settings.panel.back"
        self.back(page="settings", phase="game")
        for name in ("profile", "library", "songs", "classes", "import", "account", "system", "apply"):
            self.step = "settings." + name
            self.open(name)
            if name in ("library", "songs", "classes", "import"):
                self.wait(page="settings", phase=name)
                self.call("scene.refresh")
            self.check("ConfigPage-" + name, page="settings", phase=name)
        self.step = "settings.back"
        self.back(page="lobby")
        self.guest("pk", "lobby", "rooms", "PkSignIn")
        self.step = "modes"
        self.open("modes")
        self.check("classic-4", "classic-5", "classic-6", "papa", page="modes")
        self.guest("online", "modes", "signin", "OnlineLogin")

    def browse(self, selections):
        for keys in (4, 5, 6, None):
            mode = "classic" if keys else "papa"
            dest = f"classic-{keys}" if keys else mode
            self.step = dest + ".catalog"
            self.open(dest)
            catalog = dict(mode=mode, phase="catalog")
            if keys:
                catalog["keys"] = keys
            self.wait(**catalog)
            self.call("scene.refresh")
            self.check("filter" if keys else "PapaHome", **catalog)
            if not keys:
                self.step = "papa.arena"
                self.call("scene.activateNamed", name="PapaArenaRank")
                self.check("PapaHome", mode=mode, phase="arena")
                self.step = "papa.arena.back"
                self.back(**catalog)
            selection = next((c for c in selections if c.get("keys") == keys), None)
            if selection:
                chart = dict(mode=mode, chartId=selection["id"])
                self.step = dest + ".detail"
                self.call("scene.selectChart", **selection)
                self.check("btnStart" if keys else "PapaStart", phase="detail", **chart)
                self.step = dest + ".history"
                self.call("scene.roundAction", action="history")
                self.check("HistoryBack" if keys else "PapaHome", phase="history", **chart)
                self.step = dest + ".history.back"
                self.back(phase="detail", **chart)
                self.back(**catalog)
            self.step = dest + ".back"
            self.back(page="modes")
        self.step = "modes.back"
        self.back(page="lobby")

    def retry(self, selection):
        mode, chart_id = selection["mode"], selection["id"]
        self.step = mode + ".retry"
        chart = dict(mode=mode, chartId=chart_id)
        self.call("scene.selectChart", **selection)
        self.wait(phase="detail", **chart)
        self.call("scene.roundAction", action="start" if mode == "classic" else "autoStart")
        ids = []
        for attempt in range(2):
            entry = self.wait(phase="items", **chart)
            identity = entry["roundId"]
            require(identity and identity not in ids, "Restart reused a round")
            ids.append(identity)
            self.call("scene.roundAction", action="confirm")
            self.wait(phase="playing", roundId=identity, **chart)
            self.call("scene.roundAction", action="pause")
            self.wait(phase="paused", roundId=identity, **chart)
            self.call("scene.roundAction", action="retry" if not attempt else "return")
        self.wait(mode=mode, phase="catalog")
        require(not self.call("round.state")["active"], "Round not released after exit")
        self.record(roundIds=ids)

    def run(self, charts, retry, sample_ms, timeout):
        info = self.call("system.info")
        require(info["package"] == "com.rmengine64.dev", "Requires RM64 dev")
        state = self.call("scene.state")
        require(state.get("foreground") and state.get("page") == "lobby" and not state.get("busy"),
                "Start at an idle foreground lobby")
        require(not self.call("round.state")["active"] and self.call("library.importStatus").partition("\n")[0] not in ("importing", "picking"),
                "Round or import in progress")
        before = self.call("library.summary")
        require(before.get("status") == "ready", "Local library is not ready")
        catalog = {c["id"]: c for c in self.call("library.charts")}
        for c in charts:
            match = catalog.get(c["id"])
            require(match and match["mode"] == c["mode"] and match.get("available", True)
                    and c.get("keys", match.get("keys")) == match.get("keys"), "Invalid local chart")
            if c["mode"] == "classic":
                c["keys"] = match["keys"]
        self.record(targetFps=info["targetFps"], charts=before["charts"], runs=before["runs"])
        self.step = "library.scan"
        scan = self.call("library.scan")
        require(scan["ok"] and not scan["changedCharts"], "Library scan reported missing or changed files")
        self.record(charts=scan["chartsChecked"])
        self.step = "library.verify"
        verdict = play(self.client, "play.verify", {}, cancelled=self.cancelled)
        require(not verdict["failed"] and not verdict["remaining"], "Local chart verification failed")
        self.record(charts=verdict["passed"])
        self.navigation()
        self.browse(charts)
        if retry:
            for mode in ("classic", "papa"):
                selection = next((c for c in charts if c["mode"] == mode), None)
                if selection:
                    self.retry(selection)
        for selection in charts:
            self.step = selection["mode"] + ".play"
            result = play(self.client, "play.run", dict(selection, pause=True, sampleMs=sample_ms,
                                                       timeoutSeconds=timeout), cancelled=self.cancelled)
            require(result["ok"], f"Playback failed: {result}")
            require(result["result"]["score"] > 0, "No score from replay")
            self.record(round=result)
        if charts:
            self.step = "catalog.back"
            self.back(page="modes")
            self.back(page="lobby")
        self.step = "final"
        self.wait(page="lobby")
        after = self.call("library.summary")
        require(not self.call("round.state")["active"], "Round not released")
        require(all(before[k] == after[k] for k in ("libraryId", "songs", "charts", "recycled")),
                "Library changed during acceptance")
        saved = after["runs"] - before["runs"]
        require(saved == sum(c["mode"] == "classic" for c in charts), "Unexpected history change")
        self.record(page="lobby", savedRuns=saved)


def execute(client, params, progress=None, cancelled=None):
    if set(params) - {"charts", "retry", "sampleMs", "timeoutSeconds"}:
        raise ValueError("Unknown acceptance option")
    charts = params.get("charts", [])
    if not isinstance(charts, list) or len(charts) > 256:
        raise ValueError("Expected at most 256 local charts")
    selections = [_selection(c) for c in charts]
    retry = params.get("retry", False)
    sample_ms = params.get("sampleMs", 2000)
    timeout = params.get("timeoutSeconds", 300)
    if type(retry) is not bool or (retry and not charts):
        raise ValueError("retry requires explicit local charts")
    if type(timeout) is not int or not 5 <= timeout <= 1800:
        raise ValueError("Expected timeoutSeconds 5..1800")
    if type(sample_ms) is not int or (sample_ms != 0 and not 250 <= sample_ms <= 60000):
        raise ValueError("sampleMs must be 0 or 250..60000")
    suite = Suite(client, progress, cancelled)
    started = monotonic()
    try:
        suite.run(selections, retry, sample_ms, timeout)
    except (RuntimeError, OSError, KeyError, ValueError) as error:
        suite.record("failed", error=str(error), lastState=suite.state)
    counts = {key: sum(r["status"] == key for r in suite.rows) for key in ("passed", "failed", "skipped")}
    return dict(counts, ok=not counts["failed"] and not counts["skipped"], requestedRounds=len(selections),
                completedRounds=sum("round" in r for r in suite.rows),
                elapsedMs=round((monotonic() - started) * 1000), results=suite.rows)
