# RM64 游戏 API 与 MCP

调试包提供同一套游戏操作，可以从 [Python SDK 与命令行](rm64_api.py) 或 [MCP 服务](rm64_mcp.py) 调用。正式包不复制 Android 开发接口类，场景只在 Android 调试构建注册监听。工具通过 ADB 的 `run-as com.rmengine64.dev` 访问应用私有缓存。没有导出的 Android 组件或额外的网络服务。

## 连接

1. 用 [Android 构建入口](../bridge/jsb/build_android.py) 生成 dev APK，安装后启动至主界面。确认设备允许 USB 调试，并在 `adb devices` 里核对目标序列号。
2. 需要本地曲库时，在游戏配置中授权访问共享目录。开发包和正式包都使用 `RM64/local-v5`。写入会影响同一设备上的共享曲库。建议用专门的测试实例。
3. SDK 和 CLI 只依赖 Python 标准库与 ADB。以下命令从仓库根目录执行，将 SERIAL 替换成实际设备标识，ADB 不在 PATH 时加 `--adb` 指定绝对路径。

```sh
python tools/rm64_api.py --serial SERIAL system.info
python tools/rm64_api.py --serial SERIAL scene.state
python tools/rm64_api.py --serial SERIAL scene.controls
python tools/rm64_api.py --serial SERIAL library.summary
python tools/rm64_api.py --serial SERIAL classic.catalog '{"keys":4}'
python tools/rm64_api.py --serial SERIAL library.importZip --zip ./sample.zip
```

```python
from tools.rm64_api import Client

game = Client("SERIAL", timeout=60)
print(game.call("library.summary"))
for keys in (4, 5, 6):
    charts = game.call("classic.catalog", {"keys": keys})
    print(keys, len(charts))
```

## MCP 接入

在本地虚拟环境运行 `python -m pip install -r tools/requirements-mcp.txt`。在支持 stdio 的客户端填写以下配置，替换为实际路径和设备。启动命令只使用标准输入输出通讯。

```json
{
  "mcpServers": {
    "rm64": {
      "command": "/absolute/path/to/venv/python",
      "args": ["/absolute/path/to/tools/rm64_mcp.py", "--serial", "SERIAL", "--adb", "/absolute/path/to/adb"]
    }
  }
}
```

- 默认 31 项查询。MCP 名称为 `rm64_` 加 API 名，将句点换成下划线，保留大小写。例如 `rm64_classic_catalog`。
- 加入 `--import-root` 和专用目录路径后可用 `rm64_library_importZip`，参数 path 为该目录内的 ZIP 文件。服务会解析真实路径，拒绝目录外文件。
- 加入 `--control` 可调用页面操作、触摸、谱面及分类编辑等 34 项工具。界面操作可触发账号、网络和持久化操作，包括借助游戏界面手动导入。只给可信客户端开放，在客户端保留对写入、购买、登录、删除和对局退出的确认。导入目录限制只针对 SDK 文件传输，不能限制使用者在 Android 系统文件选择器里的选择。
- 在 --control 基础上加入 --destructive 额外开放 song.purge 和 class.delete。两项都要求 confirm 为 true。前者只允许清除已在回收区的曲目。此开关只针对专用工具，操作可见控件仍可能触发删除。
- 开启全部选项后提供 68 项工具，其中 60 项游戏方法、8 项桌面组合方法。通过 MCP 的 `tools/list` 获取每项参数、枚举与读写标注。命令行和 Python 直接由本地用户调用，具备调试包完整开发权限。

## 操作范围

| 区域 | 查询 | 操作 |
| --- | --- | --- |
| 系统、页面 | system.info、system.diagnostics、scene.state、scene.controls、scene.wait | scene.open、scene.activate、scene.activateNamed、scene.back、scene.refresh |
| 音频、显示、资料 | audio.state、display.settings、profile.get | display.setLimit、profile.name、profile.resetName、profile.resetAvatar |
| 曲库 | library.summary、library.scan、library.importStatus、library.charts | library.importZip、library.applyScan |
| 曲目 | song.list、song.detail、song.verify | song.edit、song.rating、song.default、song.trash、song.restore、song.purge |
| 分类 | class.list、class.members | class.create、class.rename、class.move、class.publish、class.saveMembers、class.delete |
| 经典 | classic.catalog、classic.filters、classic.detail、classic.history、classic.roles、classic.settings | classic.setSpeed、classic.setCustomSpeed、classic.setOffset、classic.setOptions、classic.setRole、classic.setPanel |
| 星动 | papa.catalog、papa.detail、papa.role | scene.selectChart、scene.roundAction |
| 演奏 | round.state、play.verify、performance.sample | scene.selectChart、scene.roundAction、input.gesture、input.multiTouch、classic.drive、play.run、play.batch、acceptance.run |
| 联网和 PK | online.state、pk.state 仅返回启用状态、认证阶段与服务能力 | 通过可见页面操作。登录、准入、支付、回执、提交、匹配仍在游戏内处理 |

导航依据当前可见控件执行。先读 scene.state，再取 scene.controls。主页可尝试 modes、settings、roles、announcement、pk。进入 modes 后可以选择 classic-4、classic-5、classic-6、papa、online。配置入口包括 game、profile、library、songs、classes、import、account、system、apply。使用 `scene.open` 时传 `{"page":"modes"}`。切页或列表变化后重新读取控件，将当前 id 传给 scene.activate。异步加载期间动作回执只表示已经触发，应重新读取状态判断结果。不能激活隐藏或已禁用的按钮。

scene.activateNamed 仅在同名可见控件唯一时执行，列表中重名的行应读取当前 ID。在线、PK 和排名页可操作当前允许的可见按钮，脱敏控件名称不能当作歌曲或房间的业务 ID。登录凭据、系统文件选择器、头像裁切和授权保留人工操作。不会导出登录令牌或原始诊断日志。

input.gesture 在当前调试包的 Activity 内派发单指手势。x、y 以游戏窗口左上角为原点，坐标单位为像素。可选 endX、endY 和 durationMs，默认按住 60 毫秒，范围 16 到 3000 毫秒。系统文件选择器和登录弹窗不接受跨窗口触摸。没有指定音符判定、直接写分或任意执行 JavaScript 的接口。

曲包导入沿用系统选择器后的解包、谱面验证和入库代码。成功后在本地经典选歌、曲库配置等页面可请求 scene.refresh，其他页面可退回重新进入。游戏原有文件格式和导入规则见 [客户端说明](../app/README.md)。设置与曲库变更在空闲时进行，页面已缓存的选项应离开后重进核对。

## 显示模式与目标帧率

默认设置为 0。游戏在当前分辨率下向 Android 请求最高刷新率，使用该模式的刷新率作为目标 FPS。支持 120、144、165、240 Hz 或更高刷新率的设备均可自动选择。屏幕仅有 60 或 90 Hz 时会跟随屏幕。实际呈现速度还受系统调度、模拟器及负载影响。

如需自定义上限，可在应用设置页填写正整数后应用并重启，或用 `display.setLimit` 传入 `{"rate":137}` 后在下次启动生效。游戏优先使用与自定义值一致的同分辨率显示模式。若设备没有对应模式，则选择同分辨率最高刷新率，由引擎限制目标 FPS。例如设备只报告 15 和 240 Hz 时，填写 120 会使用 240 Hz 屏幕模式和 120 FPS 渲染目标。已有手动设置继续保留，`{"rate":0}` 恢复自动最高。用 `display.settings` 分别查看保存值 preference、屏幕刷新率 measuredHz 和当前目标 targetFps。

## 场景自动化验收

从空闲的前台大厅开始，要求有可用的本地曲库。MCP 需要 --control，工具名为 `rm64_acceptance_run`。不传谱面时只检查页面、曲库和游客入口，不开始演奏。检查覆盖角色、公告、面板预览、九个设置页、选模式、经典三种键数和星动目录、星动排行页与回到大厅。游客检查只确认登录控件存在，不触发登录。服务未开启或已登录时在结果标为 skipped。

```sh
python tools/rm64_api.py --serial SERIAL --progress acceptance.run
python tools/rm64_lab.py work/lab --mixed
```

第二条命令生成额外的静音混合谱 ZIP，包含双向滑动、短长按、双指组合和全轨和弦。将它与基础样本的 Touch 包导入后可进行带演奏的回归。以下代码筛选这两组样本，选择经典 4K、5K、6K 和一张星动。

```python
from tools.rm64_api import Client

game = Client("SERIAL", timeout=60)
charts = [
    {k: c[k] for k in ("mode", "keys", "id") if k in c}
    for c in game.call("library.charts")
    if c["title"] == "RM64 Lab Mixed"
    or (c["title"] == "RM64 Lab Touch" and c["difficulty"] == 0)
]
assert len(charts) == 4
result = game.call("acceptance.run", {"charts": charts, "retry": True, "sampleMs": 3500})
print(result)
```

显式传入 charts 后，会按键数和模式检查代表谱面的详情及历史页，再对每张谱执行暂停、恢复、演奏、结算与成绩回读。retry 为 true 时还会在每个选中模式的第一张谱面检查暂停重试、换局编号和退出。经典演奏会写入本地成绩。sampleMs 为 0 时不采样。timeoutSeconds 约束每局，默认 300 秒，MCP 总超时应覆盖整个验收。进度和结果包含检查点名称。失败后停止，不自动重试写操作。结果的 passed、failed、skipped 分开统计，所有检查点均通过时 ok 才为真。该验收不会代替真机、真实账号、支付、线上对战和人工画面验收。

## 本地批量验证与整局演奏

可选用 [静音样本生成器](rm64_lab.py)。安装 ffmpeg 后运行 `python tools/rm64_lab.py work/lab`，将生成三个独立 ZIP，已有同名文件不会被覆盖。它们包含经典 4、5、6 键各三张谱、双指到四指的 17 音符和弦谱，以及两组各三张的星动谱。518 的星动坐标用于画面边界，Touch 的星动坐标位于默认镜头中心。用 library.importZip 分别导入，建议使用隔离的模拟器。

以下示例从已导入的本地曲库选择测试曲。把查询词换成自己的测试曲名。歌曲名只用来筛选，实际操作使用唯一谱面 ID。先停在大厅、模式页或本地选歌页，保持游戏在前台。

```python
from tools.rm64_api import Client

game = Client("SERIAL", timeout=60)
check = game.call("play.verify")  # 遍历所有本地目录，读取原生详情，不产生演奏记录
print(check["passed"], check["failed"])
catalog = game.call("library.charts", {"q": "RM64 Lab"})
charts = [{k: c[k] for k in ("mode", "keys", "id") if k in c} for c in catalog]
if charts:
    one = game.call("play.run", {**charts[0], "pause": True, "sampleMs": 2000})
    print(one)
    if one["ok"] and len(charts) > 1:
        print(game.call("play.batch", {"charts": charts[1:], "timeoutSeconds": 300}))
```

- `play.verify` 验证能否读取目录中的谱面详情，单项失败后继续。检查音频和关联文件请再用 `library.scan` 或 `song.verify`。需要实测加载、触控、结算、返回和记录变化时使用 `play.run` 或 `play.batch`。批量演奏必须明确传 1 到 256 个谱面。星动省略 keys。
- 开局依次调用 `scene.selectChart`、`scene.roundAction` 的 start（星动自动演奏用 autoStart）和 confirm。脚本等待 detail、items、playing、result、catalog，按需执行 pause 和 resume。手动编排还可调用 history、retry、return。动作只在对应控件可交互时执行，脚本不会购买道具。局中可用 `scene.state` 读取回执，或用 `scene.wait` 等待同一帧同时满足给出的 page、mode、phase、roundId、chartId 条件。
- 经典回放从当前本地对局最近的可见音符和判定时钟规划触摸。每次 `classic.drive` 必须带匹配的 roundId 和谱面 id，处理未来 1.8 秒内的音符，单次最多派发 2 秒。返回 contacts、maxPointers、skipped 和 truncated 等统计。长按跨窗口、复杂连接、密集谱面和主机调度延迟都可能造成漏判。分数和结局以原引擎为准，回放不保证全连。经典自动操作走普通本地存档路径，会增加共享曲库的历史记录。星动使用本地调试自动演奏，预期不增加记录。
- `play.batch` 报告 requested、attempted、passed、failed、remaining 和逐局 results。每局包含观测阶段、输入、结果及前后历史。completed 表示引擎完成结算，ok 还检查输入计划是否完整、历史增量和性能采集异常。完整派发不保证全部命中。CLI 加 `--progress` 会逐谱输出 JSON 到标准错误，最终报告写入标准输出。传入 progressToken 的 MCP 客户端会收到逐谱进度通知。取消请求后停止安排后续对局，已经派发到游戏的动作可能执行完毕。发生失焦、超时、切局、写入异常等情况时停止下发后续操作，先检查 scene.state 和 round.state。超时不会撤销已提交的动作。默认每局 300 秒，可设 5 到 1800 秒。ADB 的 --timeout 限制单次请求，MCP 客户端的总等待时间需要覆盖整个批次。
- 局内传 sampleMs 可同时采集一段性能数据。也可单独调用 `performance.sample`，参数 durationMs 为 250 到 60000，默认 2000。采集前台开发进程的 SurfaceFlinger 帧间隔、P50/P95/P99、CPU、PSS、RSS，不重置全局统计。CPU 使用率按单核计，可超过 100%。refreshHz 是显示刷新率，fps 是实测呈现帧率。jankCount 按 1.5 倍刷新周期统计，低帧率上限也会触发。注意 available、reason、historyGaps 和 CPU 来源，数据不完整时可能没有 FPS。

## 多指触摸

`input.multiTouch` 示例为双指同时按下，第二指滑动后松开。坐标以当前游戏窗口左上角为原点，先通过 scene.controls 检查窗口宽高。每条轨迹至少两个点，毫秒时间相对于本次调用起点，严格递增。ID 范围 0 到 31，松开后可复用。单次上限为 15 秒、256 条轨迹、合计 1024 点、同时 10 指。窗口失焦、尺寸或对局所有者变化时取消。该工具可触发游戏内操作。

```json
{"contacts":[
  {"id":0,"points":[{"ms":0,"x":400,"y":600},{"ms":100,"x":400,"y":600}]},
  {"id":1,"points":[{"ms":0,"x":800,"y":600},{"ms":180,"x":920,"y":600}]}
]}
```

## 维护与验证

[场景接口](../app/assets/scripts/pages/game-api.ts) 处理当前页面及控件，[Android 调试入口](../bridge/jsb/android/dev/Rm64DevApi.java) 调用已有业务代码。每次请求用随机 32 位十六进制 ID，SDK 先写临时文件并校验大小，再原子发布 .req。应用串行处理请求，向同目录发布 .res。超时不会自动重试或取消已受理操作。检查实际状态后再决定是否重新提交。应用关闭时发送的请求不在后续启动时自动重放。超时、应用退出、系统清理缓存均可能使回执不可用。

新增操作时同步维护对应游戏实现和 MCP 的 registry。协议测试会检查两边方法集合一致。执行以下命令验证传输、权限范围、场景和业务回归。

```sh
python -B -m unittest discover -s tools/tests -p 'test_*.py'
python -B bridge/jsb/tests/run_display_rate_host.py --android-jar /path/to/android.jar
python -B bridge/jsb/tests/run_dev_touch_host.py --json-jar /path/to/json.jar
python -B bridge/jsb/tests/run_dev_replay_host.py --json-jar /path/to/json.jar
node --experimental-transform-types --test app/tests/game-api.test.mjs
```

MCP 测试需要安装可选依赖。模拟服务和主机回归不能证明设备的触摸、动画、网络响应或存档行为。账号、真实服务器数据、个人曲库、凭据与设备截图不进入公共仓库。
