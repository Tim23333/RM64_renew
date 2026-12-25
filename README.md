# RM64

RM64 是面向 Android ARM64 的节奏游戏客户端，包含经典 4K、5K、6K 和星动两种玩法。基于 **0.518** 开发，支持 Android 8.0（API 26）及以上版本，目标架构为 `arm64-v8a`。

Cocos Creator 负责页面和演奏展示。两个独立的 C++ 核心分别推进谱面、输入判定、时间轴和结算。Android 层处理音视频、触摸、曲库、存档与网络请求。

调试包支持 [游戏 API、Python SDK 与 MCP](tools/README-game-api.md)，可查询曲库、导入曲包、读取页面控件、派发多指触摸、批量演奏本地经典与星动谱面并采集性能。使用 `acceptance.run` 可自动验收前台页面和指定谱面的演奏流程。

游戏默认请求当前分辨率支持的最高刷新率。可在应用设置中输入自定义目标帧率，填 0 恢复自动最高，重启生效。

修改代码前可先查看[模块职责和跨语言测试](CONTRIBUTING.md)。

## 从哪里开始

| 目录 | 内容 |
| --- | --- |
| [app](app/) | Cocos Creator 工程、TypeScript 页面、布局、图集和页面测试 |
| [core/classic](core/classic/) | 经典 IMD 读谱、长条与折线、角色技能、SuperTime、计分和回放 |
| [core/papa](core/papa/) | 星动 MDE 读谱、触点、轨迹、计分和独立会话 |
| [bridge/jsb](bridge/jsb/) | Android 平台桥、JNI、SQLite、联网接口、构建与包体验证 |
| [tools](tools/) | [旧曲库转换](tools/README-convert-legacy-library.md)和资源整理工具 |

## 在电脑上运行测试

从仓库根目录执行以下命令。两个核心可以独立构建，使用 CMake 3.20 或更高版本和支持 C++17 的 C/C++ 编译器。

```sh
cmake -S core/classic -B work/test-classic -DBUILD_TESTING=ON
cmake --build work/test-classic --parallel 2 --config Release
ctest --test-dir work/test-classic -C Release --output-on-failure --parallel 2

cmake -S core/papa -B work/test-papa -DBUILD_TESTING=ON
cmake --build work/test-papa --parallel 2 --config Release
ctest --test-dir work/test-papa -C Release --output-on-failure --parallel 2
```

页面与构建检查使用 Node.js 24 和 Python 3.12。

```sh
node --experimental-transform-types --test "app/tests/*.test.mjs" bridge/jsb/tests/round-session.test.cjs
python -B -m unittest discover -s bridge/jsb -p "test_p0_*.py"
```

部分专项测试需要自行准备谱面、参考数据、Android SDK、Java 依赖或服务端测试样本。仓库不包含玩家存档、账号数据、完整歌曲库或服务端实现。

## 构建 Android APK

先确认 [构建清单](bridge/jsb/build-inputs.json) 中的文件齐全。下列命令会把输入复制到一个新目录，生成校验记录，便于在安装工具链之前检查源码。

```sh
python -B bridge/jsb/build_android.py --profile dev --version-code 518 --version-name 0.518 --out work/stage-518 --stage-only
```

完整打包使用 Cocos Creator 3.8.8、JDK 21、Gradle 8.11.1、Android SDK 36、Build Tools 36.0.0、NDK 21.4.7075529 和 CMake 3.22.1。具体参数见 [Android 构建和校验指南](bridge/jsb/README.md)。

同一份源码提供调试和正式签名两种构建配置。自行调试请使用 `dev`，包名为 `com.rmengine64.dev`。正式包 `com.rmengine64.rm64` 保留签名证书校验，签名私钥和密码不随源码分发。联网功能还需要服务端准入。请勿在 Issue 中上传真实账号、令牌、数据库或未脱敏的设备日志。

## 手动上报问题

在「配置中心 → 诊断与关于 → 问题上报」点击「上传日志」。Android 会显示当前配置的接收服务器和日志大小。只有在系统弹窗中再次点击「上传日志」才发送本次报告。无需登录，服务器仍校验应用身份。成功后请记下报告编号和到期时间。

- 上报范围是 RM64 当前留存在本机的应用日志，跨进程重启轮转保存，最多约 16 MiB。预览只显示 40 行。不会附带曲库、存档、截图或其他应用的日志。
- 发送前会遮蔽常见密码、令牌、Cookie、QQ 等字段及网址查询参数。日志仍可能包含设备信息、歌曲名、路径及其他账号相关内容。可以先用「导出全部日志」查看本地原文。
- 服务器默认保留 7 天。本地日志沿用原来的轮转及手动清理机制。启动、崩溃、登录失败、网络恢复和打开诊断页都不会自动上传。上传失败后不排队、不自动重试。
- 服务端需要支持 `POST /api/v1/diagnostics/logs`。调试包默认使用本机回环测试服务，正式包默认使用游戏 HTTPS 服务。API 与 MCP 没有直接提交日志或确认上传的操作。

## 许可

- 本项目自有程序代码采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。
- [TinyXML-2](core/papa/third_party/tinyxml2/LICENSE.txt) 等第三方代码保留各自的许可和版权声明。
- 随项目提供的图像、音效、音乐及相关名称和商标不在上述代码授权范围内。单独使用或再分发时，请确认相应权利。
