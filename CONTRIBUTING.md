# RM64 开发约定

## 先确定规则归属

| 规则 | 实现位置 | 需要验证的边界 |
| --- | --- | --- |
| 经典谱面、长条、判定、调速和分数 | [core/classic](core/classic/) 的 C++17 | 读谱、计分、回放、练习、原生会话 |
| 星动谱面、触点、轨迹和计分 | [core/papa](core/papa/) 的 C++17 | MDE、轨迹夹具、独立会话 |
| 原生接口和快照编码 | [bridge/jsb/android](bridge/jsb/android/) 的 C++ | 参数长度、所有权、JNI 异常、字段顺序、整数精度 |
| 网络、缓存、账户、音视频、输入采集和 SQLite | [Android 平台层](bridge/jsb/android/src/com/cocos/game/) 的 Java | Android SDK、线程与生命周期、事务、取消、离线恢复 |
| 场景、页面、交互和绘制 | [app/assets/scripts](app/assets/scripts/) 的 TypeScript | 端口签名、回执顺序、页面切换、显示投影 |
| 构建、曲库转换和主机测试 | Python、CMake、Node.js | 独立检出、合成夹具、输入清单与产物校验 |

新增玩法规则先写进所属 C++ 核心。平台层把用户输入、文件和系统事件转换为核心参数。页面从快照读取判定结果。网络字段名、文件格式和核心枚举的转换在相应边界集中维护。

### 一条经典谱面的路径

1. 下载时，Java 校验清单身份、长度、摘要与文件封装。IMD 音符以最多 512 条完整记录为一块，交给 Rm64ClassicProbe。每次下载使用自己的计数，取消不会留下原生句柄。
2. C++ 的 ImdNoteScan 和 readImd 共用 decode_note。前者检查分块内容和链条数量，后者在完整谱面上确定前后节点。缓存命中和本地导入同样由原生读谱器判断可用性。
3. prepare_scoring 计算分数上限所需的判定数量，并保存演奏使用的长条计分间隔。练习范围以手势起点决定。文件里的记录编号在镜像、计分和显示中保持一致。
4. 原生快照经 JNI 传给 Android。Java 核对局号后交给页面，TypeScript 投影音符。同一局的触摸和暂停回调由 Rm64GameplayOwner 同时登记和释放。

### 对局和联网的职责

- 经典入口 Rm64ClassicRound 持有活动对局、同步锁和原生句柄。Rm64ClassicState 把触摸、暂停、恢复等请求转成原生命令，读取 C++ 返回的阶段。Rm64ClassicPlayback 协调媒体时钟和音效。Rm64ClassicRecords 管理本地写入、在线成绩队列和 PK 收尾，回调只作用于发起它的那一局。
- Rm64Online 负责平台入口和账户切换。Rm64OnlineCredentials 按服务器隔离凭据，Rm64OnlineRequests 追踪请求和取消，Rm64OnlineCovers 协调封面传输，Rm64OnlineResults 检查上传条件并交给原有提交逻辑。更改 HTTP、凭据存储或 PK 逻辑时分别跑对应测试。
- 星动的页面模块和平台端口见 [Cocos 客户端说明](app/README.md)。页面退出时先释放旧会话，再打开下一局。

### 经典帧的传输约定

[原生编码](bridge/jsb/android/rm64classic_round.cpp) 与 [Android 回执](bridge/jsb/android/src/com/cocos/game/Rm64ClassicFrame.java) 共享同一个分隔位置。原生帧是一个 JSON 对象。Java 读取从局号到 holdEffects 的字段，并写入本局进度。紧随其后的逗号、换行符和 `"notes":[` 标记直接转交页面的部分，其中包括音符、轨道和事件。Java 需要用到的字段必须放在分隔位置之前。只有进程内 JNI 生成的帧可走这条路径，服务器响应和用户文本仍走各自的解析与编码。

修改字段时要同时检查 [TS 元组](app/assets/scripts/pages/round-session.ts)、[JNI 测试](bridge/jsb/tests/ClassicPacketHost.java) 和 [页面投影断言](bridge/jsb/tests/classic-packet.mjs)。原生局号使用十进制字符串，Android 页面协议沿用数值局号。显示按文件记录编号排序，事件游标只前进一次。

### 写代码时

- 新规则只保留一份实现。遇到兼容问题先记录能复现的最小输入和预期行为。协议校验、持久化和资源释放分别验证各自的失败路径。
- C++ 采用值语义和 RAII。保持 C ABI 的字段宽度与枚举值稳定。变量名标明时间单位，区分主机时间、谱面时间和判定时间。
- Java 对外保留 Cocos 反射和 JNI 入口。异步操作在领取任务与写回结果时核对身份。静态方法集中在平台入口和无状态操作，资源由明确的对局或任务持有。回调不能在持有输入分发锁时执行。
- TypeScript 使用 strict。所有 Android 反射经 android-call.ts 调用，功能端口负责方法签名、回执解析和错误映射。页面只处理本页状态。保留场景 UUID、ccclass 名和序列化属性。
- 只在有输入来源或状态变化的位置校验。失败要能定位到具体操作，不记录账户凭据、完整响应或私人文件路径。保留跨进程输入检查、文件摘要、数据库事务、PK 回执和签名保护。
- 新源码沿用所在模块的缩进和换行。不要批量改写原始资源、第三方文件或引擎生成物。新增产品文件要登记到 [构建清单](bridge/jsb/build-inputs.json)，Cocos 源文件还需登记对应的 .meta。

## 如何验证

先运行 [README 中的主机测试](README.md#在电脑上运行测试)。修改跨语言协议后，再从仓库根目录运行以下离线集成测试。使用 JDK 21、CMake 3.22 以上、C++17、Python 3.12、Node.js 24、Android SDK 36 和主机 org.json 20240303。JAVA_HOME 指向 JDK 根目录。下面以单配置 Ninja 为例。

```sh
cmake -S bridge/jsb/tests/host_jni -B work/host-jni -G Ninja
cmake --build work/host-jni --parallel 2
python -B bridge/jsb/tests/run_classic_host.py --android-jar "$ANDROID_HOME/platforms/android-36/android.jar" --json-jar "$RM64_HOST_JSON_JAR" --native-dir work/host-jni
```

多配置生成器请将 --native-dir 指向实际包含动态库的配置目录。Windows PowerShell 的环境变量用 $env:ANDROID_HOME 和 $env:RM64_HOST_JSON_JAR 表示。

这个测试编译清单里的 Android Java 源码，使用 Cocos 接口桩和真实主机 JNI 库。jdeps 检查产品类依赖环。合成谱面覆盖跨块长条、前后节点、原生计分事件、64 位局号和 TypeScript 显示。缓存、角色、调速、触摸和进度分别有专项测试。符号链接测试需要主机支持创建链接，跳过项会单列。

### 页面类型检查

Creator 首次导入后会生成 `temp/tsconfig.cocos.json` 和引擎声明。使用构建目录中的 `creator-project` 运行下面的检查。将 BUILD_DIR 指向本次构建输出，CREATOR_HOME 指向编辑器安装目录。

```sh
node "$CREATOR_HOME/resources/app.asar.unpacked/node_modules/typescript/bin/tsc" -p "$BUILD_DIR/creator-project" --noEmit
```

项目使用 `Promise.allSettled`、`Object.entries` 和 `padStart`。Creator 3.8.8 生成的默认 ES2015 类型库缺少这些声明。项目的 tsconfig.json 显式选择 ES2020 标准库，并跳过引擎提供的声明文件内部检查，保留产品源码与调用的严格检查。`--lib` 只控制类型可见性，无法为运行时补齐接口。

### 性能与联网测试

给 `run_classic_host.py` 增加 `--benchmark` 可用 HotSpot 的线程分配计数器比较整帧解析和原样转发。使用相同的 JNI 回执，将三个音符重复 1、10、100 次，先核对两条路径生成的 JSON 内容，再交替预热三轮、测量七轮，输出每轮平均耗时和分配量的中位数。测量范围只包含 Java 回执处理。

登录回归使用进程内 HTTP 模拟。设置 RM64_ANDROID_JAR 指向 android.jar，RM64_HOST_JARS 指向包含 json-20240303.jar 的目录，运行 `python -B bridge/jsb/tests/run_online_login_host.py`。封面和受保护 HTTP 路径用 `python -B bridge/jsb/tests/online_cover_cache/run_host.py --android-jar "$RM64_ANDROID_JAR"` 检查。

主机测试不能替代设备验证。涉及生命周期、触摸、视频、声音或在线 PK 的修改，需要分别记录设备和在线验收范围。不要将服务器原谱、真实玩家记录、账号材料或签名私钥加入测试仓库。
