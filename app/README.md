# RM64 Cocos 客户端

[Launch.scene](assets/Launch.scene) 是 Creator 3.8.8 的启动场景，保留 UUID 14d0c67a-8cb9-4aa0-a05b-d5342d44f74f。
[LaunchSmoke](assets/scripts/LaunchSmoke.ts) 负责组装页面和连接 Android 平台。主界面提供经典、星动、在线、PK 和配置等入口。Web 预览可用于检查布局，Android 平台服务和原生演奏需要 Android 构建。

## Android 首次启动

[引擎模块配置](settings/v2/packages/engine.json) 关闭了未使用的 Bullet 和 Box2D。经典、星动和页面交互均不依赖物理世界。重新导出 Creator 工程后，检查构建日志的 `includeModules` 和 APK 内 `assets/src/cocos-js/`，确认未重新引入 `physics-ammo`、`physics-2d-box2d` 或 Bullet 的 WebAssembly 资源。

在使用 ARM 转译的模拟器上，分别记录从旧版本升级后的首次启动、重复覆盖安装后的启动和强停后的冷启动。核对进程未重启、游戏进入前台大厅且能够操作，再跑一局经典和一局星动。不要清空玩家数据来模拟首次启动。引擎日志中的 `using bullet` 仅能说明启动进度，不能据此判定崩溃根因。

## 平台和页面

- [android-call.ts](assets/scripts/pages/android-call.ts) 是 Android 反射入口。平台信息、曲库授权与导入使用 [platform-port.ts](assets/scripts/pages/platform-port.ts)。
- 经典演奏使用 [round-session.ts](assets/scripts/pages/round-session.ts) 定义回执，[classic-note-poses.ts](assets/scripts/pages/classic-note-poses.ts) 投影音符。判定、计分和节点关系来自 C++。
- 星动使用 [papa-port.ts](assets/scripts/pages/papa-port.ts) 调用平台服务并检查绘制快照的局号和阶段。[PapaVerification](assets/scripts/PapaVerification.ts) 组装页面并切换生命周期。
  [选歌和详情](assets/scripts/pages/papa-catalog.ts)、[演奏控制](assets/scripts/pages/papa-play.ts)、[演奏绘制](assets/scripts/pages/papa-play-view.ts)、[暂停](assets/scripts/pages/papa-pause.ts) 和 [结算](assets/scripts/pages/papa-result.ts) 共享 [页面资源](assets/scripts/pages/papa-page.ts)。
- 联网和 PK 页面分别使用 [online-port.ts](assets/scripts/pages/online-port.ts) 和 [pk-port.ts](assets/scripts/pages/pk-port.ts)。异步回执由相应路由核对当前页面和账户。
- 修改原生快照或反射签名后运行[跨语言测试](../CONTRIBUTING.md#如何验证)。Android 导出和签名见[构建指南](../bridge/jsb/README.md)。

## 本地曲库与资源

单曲 ZIP 包含一份 MP3 和至少一个支持的谱面。星动使用 `*_Papa_{Easy,Normal,Hard}.mde`，经典使用 `*_{4,5,6}k_{ez,nm,hd}.imd`。可附带 cover.png 或 background.png，也支持相应 JPG。曲库采用共享 v5 结构，保留已有曲目、默认谱位和历史记录的身份。导入到已有谱位时保留先前的默认谱面。

[星动布局](assets/resources/papa/layout.json) 记录图集成员、摘要和坐标。[OriginalPage](assets/scripts/OriginalPage.ts) 将布局与图集关联。更改页面模块时保留 .meta 与场景引用。
