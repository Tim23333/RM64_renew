"""Read-only performance sampling for the foreground RM64 dev AppActivity.

FPS counts new SurfaceFlinger presentations over the observed wall time.
Percentiles use nearest ranks on consecutive presentation intervals only.
Jank means an interval longer than 1.5 display periods, not Android FrameMetrics.
Process CPU uses 100 percent per core. A dumpsys fallback has its own window.
"""

import math
import os
import re
import subprocess
import time


PACKAGE = "com.rmengine64.dev"
ACTIVITY = PACKAGE + "/com.cocos.game.AppActivity"
LAYER = f"SurfaceView[{ACTIVITY}](BLAST)#0"


def _latency(text):
    lines = text.strip().splitlines()
    if not lines or not lines[0].strip().isdecimal():
        return None, []
    # The second column is actualPresentTime. Zero and INT64_MAX are not frames.
    present = set()
    for line in lines[1:]:
        fields = line.split()
        if len(fields) == 3 and fields[1].isdecimal():
            stamp = int(fields[1])
            if 0 < stamp < 2**63 - 1:
                present.add(stamp)
    return int(lines[0]) or None, sorted(present)


def _frames(samples, elapsed):
    period, baseline = samples[0]
    latest = baseline[-1] if baseline else 0
    count = gaps = jank = 0
    intervals = []
    for current_period, stamps in samples[1:]:
        if not period:
            # A missing initial dump gives no cutoff for old presentations.
            period = current_period
            latest = stamps[-1] if stamps else 0
            continue
        if not stamps:
            continue
        period = current_period or period
        fresh = [stamp for stamp in stamps if stamp > latest]
        if not fresh:
            continue
        # A stale baseline may precede the sample by seconds. Never join it
        # to the first new frame, nor join windows whose history rolled over.
        previous_count = count
        count += len(fresh)
        if latest and latest not in stamps:
            gaps += 1
        elif previous_count:
            fresh.insert(0, latest)
        for previous, current in zip(fresh, fresh[1:]):
            delta = current - previous
            intervals.append(delta)
            if period and 2 * delta > 3 * period:
                jank += 1
        latest = fresh[-1]

    result = {"available": bool(intervals), "frameCount": count, "intervalCount": len(intervals),
              "refreshHz": round(1e9 / period, 2) if period else None, "historyGaps": gaps}
    if not intervals:
        result["reason"] = ("latency_unavailable" if not period else
                            "no_new_frames" if not count else "insufficient_intervals")
        return result
    intervals.sort()
    for p in (50, 95, 99):
        result[f"p{p}Ms"] = round(intervals[math.ceil(len(intervals) * p / 100) - 1] / 1e6, 3)
    # An unreadable boundary leaves the full-window rate unknown.
    complete = samples[0][0] and samples[-1][0] and not gaps
    result.update(fps=round(count / elapsed, 2) if complete else None,
                  maxMs=round(intervals[-1] / 1e6, 3),
                  jankThresholdMs=round(1.5 * period / 1e6, 3) if period else None,
                  jankCount=jank if period else None)
    return result


def _memory(text):
    def total(field):
        match = re.search(r"\bTOTAL " + field + r":\s*([0-9,]+)", text)
        return int(match[1].replace(",", "")) if match else None

    pss, rss = total("PSS"), total("RSS")
    if pss is None:
        legacy = re.search(r"(?m)^\s*TOTAL\s+([0-9,]+)\b", text)
        if legacy:
            pss = int(legacy[1].replace(",", ""))
    return {"available": pss is not None or rss is not None, "pssKiB": pss, "rssKiB": rss}


def _ticks(text, pid):
    # /proc/PID/stat field 2 is parenthesized and can itself contain spaces.
    if not text.startswith(f"{pid} ("):
        return None
    fields = text.rpartition(")")[2].split()
    if len(fields) < 20 or not all(fields[i].isdecimal() for i in (11, 12, 19)):
        return None
    return int(fields[11]) + int(fields[12]), int(fields[19])  # utime + stime, starttime


def sample(serial, adb="adb", duration_ms=2000, timeout=30) -> dict:
    """Sample one foreground dev process. Timeout is in seconds for the whole call."""
    if not isinstance(serial, str) or not serial.strip() or serial.startswith("-"):
        raise ValueError("Specify one adb device serial")
    if type(duration_ms) is not int or not 250 <= duration_ms <= 60000:
        raise ValueError("duration_ms must be an integer in 250..60000")
    if not math.isfinite(timeout) or timeout <= 0:
        raise ValueError("Expected a positive timeout in seconds")
    deadline = time.monotonic() + timeout

    def read(script):
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError("RM64 performance sampling timed out")
        try:
            process = subprocess.run([os.fspath(adb), "-s", serial, "exec-out", "sh", "-c", script],
                                     stdin=subprocess.DEVNULL, capture_output=True, timeout=remaining)
        except subprocess.TimeoutExpired:
            raise TimeoutError("RM64 performance sampling timed out") from None
        except OSError as error:
            raise RuntimeError(f"Cannot start adb: {error}") from error
        if process.returncode:
            raise RuntimeError("adb failed while sampling RM64 dev")
        return process.stdout.decode("utf-8", errors="replace").strip()

    def foreground():
        output = read(f"pidof {PACKAGE}; dumpsys window | grep 'mCurrentFocus='")
        process, _, focus = output.partition("\n")
        if (not re.fullmatch(r"[1-9][0-9]*", process.strip())
                or not re.search(r"mCurrentFocus=[^\n]*\s" + re.escape(ACTIVITY) + r"(?=\s|})", focus)):
            raise RuntimeError("RM64 dev AppActivity must stay in the foreground")
        return int(process)

    pid = foreground()
    clock = read("getconf CLK_TCK")
    stat = f"run-as {PACKAGE} cat /proc/{pid}/stat"
    before = _ticks(read(stat), pid)
    cpu_start = time.monotonic()
    latency = f"dumpsys SurfaceFlinger --latency '{LAYER}'"
    samples = [_latency(read(latency))]
    start = time.monotonic()
    end = start + duration_ms / 1000
    # Reserve half the ~128-entry latency ring for adb and scheduler delays.
    interval = min(.4, 64 * samples[0][0] / 1e9) if samples[0][0] else .2
    while time.monotonic() < end:
        time.sleep(max(0, min(interval, end - time.monotonic(), deadline - time.monotonic())))
        if foreground() != pid:
            raise RuntimeError("RM64 dev process changed during sampling")
        samples.append(_latency(read(latency)))
    elapsed = time.monotonic() - start
    after = _ticks(read(stat), pid)
    cpu_elapsed = time.monotonic() - cpu_start
    if before and after and before[1] != after[1]:
        raise RuntimeError("RM64 dev process restarted during sampling")
    if before and after and after[0] >= before[0] and clock.isdecimal() and int(clock):
        percent = 100 * (after[0] - before[0]) / int(clock) / cpu_elapsed
        cpu = {"available": True, "percent": round(percent, 2), "source": "proc",
               "durationMs": round(cpu_elapsed * 1000)}
    else:
        report = read(f"dumpsys cpuinfo | grep -F '{pid}/{PACKAGE}:'")
        match = re.search(r"(?m)^\s*([0-9]+(?:\.[0-9]+)?)%\s+" + str(pid) + "/" + re.escape(PACKAGE) + ":", report)
        cpu = {"available": bool(match), "percent": float(match[1]) if match else None,
               "source": "dumpsys cpuinfo" if match else None, "durationMs": None}
    memory = _memory(read(f"dumpsys meminfo {pid}"))
    if foreground() != pid:
        raise RuntimeError("RM64 dev process changed during sampling")
    return {"package": PACKAGE, "pid": pid, "durationMs": round(1000 * elapsed),
            "frames": _frames(samples, elapsed), "memory": memory, "cpu": cpu}
