"""Local RM64 MCP server. Use --serial to select the Android development device."""
import argparse
import asyncio
import json
from threading import Event
from pathlib import Path

from mcp import types
from mcp.server import Server
from mcp.server.stdio import stdio_server

from rm64_api import Client, APIError


def integer(low, high):
    return {"type": "integer", "minimum": low, "maximum": high}


def one_of(*values):
    return {"type": "string", "enum": list(values)}


TEXT = {"type": "string", "minLength": 1, "maxLength": 4096}
QUERY = {"type": "string", "maxLength": 512}
BOOL = {"type": "boolean"}
IDS = {"type": "array", "items": TEXT, "maxItems": 512, "uniqueItems": True}
OFFSET = integer(0, 2147483647)
PIXEL = integer(0, 32767)
KEYS = integer(4, 6)
PAGES = one_of("modes", "roles", "announcement", "settings", "pk", "classic-4", "classic-5",
               "classic-6", "papa", "online", "game", "profile", "library", "songs",
               "classes", "import", "account", "system", "apply")


def tool_name(method):
    return "rm64_" + method.replace(".", "_")


MODE = one_of("classic", "papa")
CHART = {"mode": MODE, "id": TEXT, "keys": KEYS}
CHARTS = {"type": "array", "minItems": 1, "maxItems": 256, "items": {
    "type": "object", "properties": CHART, "required": ["mode", "id"], "additionalProperties": False}}
RUN = {"timeoutSeconds": integer(5, 1800), "sampleMs": {"anyOf": [{"const": 0}, integer(250, 60000)]}, "pause": BOOL}
ROUND_ID = {"anyOf": [TEXT, integer(1, 9223372036854775807)]}
POINT = {"type": "object", "properties": {"ms": integer(0, 15000),
         "x": {"type": "number", "minimum": 0}, "y": {"type": "number", "minimum": 0}},
         "required": ["ms", "x", "y"], "additionalProperties": False}
CONTACTS = {"type": "array", "minItems": 1, "maxItems": 256, "items": {
    "type": "object", "required": ["id", "points"], "additionalProperties": False,
    "properties": {"id": integer(0, 31), "points": {
        "type": "array", "minItems": 2, "maxItems": 1024, "items": POINT}}}}


def registry(control=False, allow_import=False, destructive=False):
    specs = {}

    def add(method, description, *, write=False, optional=(), **fields):
        name = tool_name(method)
        schema = {"type": "object", "properties": fields, "additionalProperties": False,
                  "required": [key for key in fields if key not in optional]}
        specs[name] = (method, types.Tool(
            name=name, description=description, inputSchema=schema,
            annotations=types.ToolAnnotations(readOnlyHint=not write, destructiveHint=write,
                                             openWorldHint=method.startswith(("scene.", "input.")) and write)))

    add("system.info", "Read Android version, game API version, focus and target frame rate.")
    add("scene.state", "Read the active game page, mode and phase.")
    add("scene.controls", "List current visible controls and centers in window pixels. Refresh after navigation.")
    add("round.state", "Read the current gameplay owner without consuming game events.")
    add("library.summary", "Read local v5 library readiness and counts.")
    add("library.importStatus", "Read the last in-game import status. Check after an uncertain write.")
    add("library.scan", "Inspect local library media without applying changes.")
    add("song.list", "Page through songs or trash. Use empty q for all.", q=QUERY, trash=BOOL, offset=OFFSET)
    add("song.detail", "Read local song and chart metadata.", songId=TEXT, offset=OFFSET)
    add("song.verify", "Verify one song's media.", songId=TEXT)
    add("class.list", "List local playlists and selection order.")
    add("class.members", "Read members by playlist ID.", playlistId=TEXT, q=QUERY, offset=OFFSET)
    add("classic.catalog", "List Classic charts for one key count.", keys=KEYS)
    add("classic.filters", "Read Classic filters.", keys=KEYS)
    add("classic.detail", "Read a Classic chart and its local score summary.", id=TEXT)
    add("classic.history", "Read Classic scores for the exact chart revision.",
        id=TEXT, revision=TEXT, sort=one_of("score", "time"), offset=OFFSET)
    add("classic.settings", "Read speed, effects, timing and panel settings.")
    add("classic.roles", "Read Classic role choices and selection.")
    add("papa.catalog", "List local PaPa charts.")
    add("papa.detail", "Read a PaPa chart and its score summary.", id=TEXT)
    add("papa.role", "Read the selected PaPa role.")
    add("online.state", "Read network readiness, authentication phase and permitted capabilities, without credentials.")
    add("pk.state", "Read whether PK is available to this game session.")
    add("system.diagnostics", "Read version, refresh rate and diagnostic counts without raw logs.")
    add("audio.state", "Read audio focus, output, cue and playback state.")
    add("display.settings", "Read display preference and actual refresh rate.")
    add("profile.get", "Read local nickname, revision and avatar presence.")
    add("performance.sample", "Measure foreground game frame intervals, CPU and memory via ADB.",
        durationMs=integer(250, 60000), optional=("durationMs",))
    add("library.charts", "Search local charts by title, artist or ID. Omit filters for the entire catalog.",
        mode=MODE, keys=KEYS, q=QUERY, optional=("mode", "keys", "q"))
    add("play.verify", "Open chart details and inspect metadata without starting play. Omit charts for all local charts.",
        charts=CHARTS, optional=("charts",))
    add("scene.wait", "Wait for at least one specified condition. All supplied fields must match the same snapshot.",
        page=TEXT, mode=TEXT, phase=TEXT, chartId=TEXT, roundId=ROUND_ID,
        optional=("page", "mode", "phase", "chartId", "roundId"))
    if allow_import:
        add("library.importZip", "Import a local song ZIP under the configured import root. May update the shared library. Never retry blindly.",
            write=True, path=TEXT)
    if control:
        add("scene.activateNamed", "Activate exactly one visible control by name. May trigger online actions.",
            write=True, name=TEXT)
        add("scene.selectChart", "Open a local chart from lobby, modes or catalog. Omit keys for PaPa.",
            write=True, **CHART, optional=("keys",))
        add("scene.roundAction", "Run an available local round control. autoStart is PaPa only. Confirm items explicitly.",
            write=True, action=one_of("start", "autoStart", "confirm", "pause", "resume", "retry", "return", "history"))
        add("input.multiTouch", "Dispatch up to ten simultaneous touches in the focused game. Increasing relative ms and window pixels.",
            write=True, contacts=CONTACTS)
        add("classic.drive", "Play one touch slice for the exact local Classic round and chart. May affect local scores.",
            write=True, roundId=ROUND_ID, id=TEXT)
        add("acceptance.run", "From idle lobby check local library, pages and guest boundaries. Explicit charts enable "
            "history, pause and playback with local score writes. Optional retry exercises restart and exit.",
            write=True, charts=CHARTS, retry=BOOL, sampleMs=RUN["sampleMs"], timeoutSeconds=RUN["timeoutSeconds"],
            optional=("charts", "retry", "sampleMs", "timeoutSeconds"))
        add("play.run", "Play one local chart to settlement and return. Classic writes local results. PaPa uses debug auto.",
            write=True, **CHART, **RUN, optional=("keys", *RUN))
        add("play.batch", "Play explicit local charts sequentially. May write local scores. Stops on uncertain state.",
            write=True, charts=CHARTS, **RUN, optional=tuple(RUN))
        add("display.setLimit", "Set a custom FPS cap for next launch. Zero selects the highest refresh at current resolution.",
            write=True, rate=integer(0, 2147483647))
        add("classic.setPanel", "Save a complete panel object as returned by classic.settings.",
            write=True, panel={"type": "object", "required": ["widthPercent", "verticalOffsetPercent", "skin"],
                               "properties": {"widthPercent": integer(50, 100), "verticalOffsetPercent": integer(-5, 5),
                                              "skin": one_of("classic", "role"), "layers": {"type": "object"}}})
        add("profile.name", "Change the local nickname.", write=True, nickname=TEXT)
        add("profile.resetName", "Restore the default local nickname.", write=True)
        add("profile.resetAvatar", "Remove the custom local avatar.", write=True)
        add("library.applyScan", "Apply an exact scan receipt, preserving earlier scores.", write=True,
            libraryId=TEXT, catalogRevision=integer(0, 9223372036854775806), recordPolicy=one_of("keep"),
            changedCharts={"type": "array", "items": {"type": "object"}})
        add("song.trash", "Move one local song to the recycle bin.", write=True, songId=TEXT)
        add("song.restore", "Restore one recycled song.", write=True, songId=TEXT)
        if destructive:
            add("song.purge", "Permanently delete a recycled song.", write=True, songId=TEXT, confirm={"const": True})
            add("class.delete", "Permanently delete a custom playlist.", write=True, playlistId=TEXT, confirm={"const": True})
        add("scene.open", "Open a currently visible destination. Go through modes or settings before subpages.",
            write=True, page=PAGES)
        add("scene.activate", "Activate an ID returned by scene.controls. May change game data or trigger online actions.",
            write=True, id=TEXT)
        add("scene.back", "Use the game's Back action. May leave a round.", write=True)
        add("scene.refresh", "Refresh the current local catalog or library configuration page.", write=True)
        add("input.gesture", "Tap, hold or swipe inside the focused game. Coordinates in window pixels, origin top left. May trigger any visible action.",
            write=True, x=PIXEL, y=PIXEL, endX=PIXEL, endY=PIXEL, durationMs=integer(16, 3000),
            optional=("endX", "endY", "durationMs"))
        add("classic.setSpeed", "Change the Classic preset.", write=True, speed=integer(1, 4))
        add("classic.setCustomSpeed", "Set custom scroll speed from a decimal string.", write=True, enabled=BOOL, text=TEXT)
        add("classic.setRole", "Select a supported local role.", write=True, roleId=integer(0, 65535))
        add("classic.setOffset", "Change Classic timing offset in milliseconds.", write=True, ms=integer(-200, 200))
        add("classic.setOptions", "Set Classic effects and mirror.", write=True, superTime=integer(0, 2),
            gameEffect=integer(0, 3), mirror=BOOL)
        add("song.edit", "Update local song metadata.", write=True, songId=TEXT, title=TEXT, artist=QUERY, delayMs=OFFSET)
        add("song.default", "Select the default chart in its slot.", write=True, songId=TEXT, chartId=TEXT)
        add("song.rating", "Set a local chart rating.", write=True, songId=TEXT, chartId=TEXT, rating=integer(0, 65535))
        add("class.create", "Create a playlist.", write=True, name=TEXT)
        add("class.rename", "Rename a custom playlist.", write=True, playlistId=TEXT, name=TEXT)
        add("class.move", "Move a playlist by one position.", write=True, playlistId=TEXT,
            delta={"type": "integer", "enum": [-1, 1]})
        add("class.publish", "Show or hide a playlist in the local game.", write=True, playlistId=TEXT, enabled=BOOL)
        add("class.saveMembers", "Change playlist members by song ID.", write=True, playlistId=TEXT, add=IDS, remove=IDS)
    return specs


def import_path(root, name):
    path = (root / name).resolve(strict=True)
    if not path.is_relative_to(root) or not path.is_file() or path.suffix.lower() != ".zip":
        raise ValueError("Choose a ZIP inside the configured import root")
    return str(path)


def create_server(client, control=False, import_root=None, destructive=False):
    server = Server("rm64")
    tools = registry(control, import_root is not None, destructive)
    lock = asyncio.Lock()

    @server.list_tools()
    async def list_tools():
        return [tool for method, tool in tools.values()]

    async def play(method, arguments):
        context = server.request_context
        token = context.meta.progressToken if context.meta else None
        loop = asyncio.get_running_loop()
        stop = Event()
        count = 0
        total = 1 if method == "play.run" else len(arguments.get("charts", [])) or None

        if method == "acceptance.run":
            total = None

        def notify(row):
            nonlocal count
            count += 1
            status = row.get("status", "passed" if row["ok"] else "failed")
            event = context.session.send_progress_notification(token, count, total, f"{row['mode']} {status}")
            asyncio.run_coroutine_threadsafe(event, loop).result(timeout=5)

        try:
            return await asyncio.to_thread(client.call, method, arguments,
                                           progress=notify if token is not None else None,
                                           cancelled=stop.is_set)
        finally:
            # An in-flight device command may finish. Do not let a disconnected client start another round.
            stop.set()

    @server.call_tool(validate_input=True)
    async def call_tool(name, arguments):
        if name not in tools:
            raise ValueError("Tool is not enabled")
        method = tools[name][0]
        try:
            if method == "library.importZip":
                arguments = {"path": import_path(import_root, arguments["path"])}
            async with lock:
                if method.startswith("play.") or method == "acceptance.run":
                    result = await play(method, arguments)
                else:
                    result = await asyncio.to_thread(client.call, method, arguments)
        except (APIError, OSError, ValueError) as exc:
            return types.CallToolResult(isError=True, content=[types.TextContent(type="text", text=str(exc))])
        return [types.TextContent(type="text", text=json.dumps(result, ensure_ascii=False, separators=(",", ":")))]

    return server


async def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--control", action="store_true", help="Allow UI control and local settings/library changes")
    parser.add_argument("--destructive", action="store_true", help="Also expose permanent song and playlist removal with --control")
    parser.add_argument("--import-root", type=Path, help="Allow importing ZIP files under this directory")
    parser.add_argument("--timeout", type=float, default=60)
    args = parser.parse_args()
    root = args.import_root.resolve() if args.import_root else None
    if root is not None and not root.is_dir():
        parser.error("Import root must be an existing directory")
    client = Client(args.serial, args.adb, args.timeout)
    server = create_server(client, args.control, root, args.destructive)
    async with stdio_server() as (reader, writer):
        await server.run(reader, writer, server.create_initialization_options())


if __name__ == "__main__":
    asyncio.run(main())
