# Summer Client 桌面界面候选方案

2026-12-18 · 技术调研 · 未做原型、性能或兼容性实测，尚未定案

## 建议先验证 Iced

目标是用 Rust 编写 macOS 和 Windows 的连接管理界面，不要求用户安装网页前端环境，也不引入额外的界面语言。操作系统的菜单、文件选择器和输入法仍需平台接口。这里不承诺全部底层依赖均由 Rust 实现。

首个原型应验证「只显示托盘 → 打开连接管理 → 关闭窗口 → 从托盘再次打开」。[Iced 的 daemon](https://docs.rs/iced/latest/iced/fn.daemon.html) 能无窗口启动，关闭所有窗口后仍运行，与这个流程吻合。它只控制界面生命周期，后台连接仍按各自的托管方式独立运行。

## 方案比较

| 候选 | 官方资料能确认的能力 | Summer Client 需要评估的取舍 |
| --- | --- | --- |
| **Iced 0.14.0** | [支持 macOS 和 Windows](https://github.com/iced-rs/iced)，有[下拉框、开关等控件](https://docs.rs/iced/latest/iced/widget/index.html)、[表格](https://docs.rs/iced/latest/iced/widget/table/index.html)与[密码输入](https://docs.rs/iced/latest/iced/widget/text_input/struct.TextInput.html)。[发布记录](https://github.com/iced-rs/iced/releases/tag/0.14.0)涉及输入法候选位置等修复。 | 首选验证。用消息更新表单、连接状态和异步操作。需实测托盘事件能否在没有窗口时唤醒界面。该版[最低 Rust 版本为 1.88](https://docs.rs/crate/iced/0.14.0/source/Cargo.toml)。 |
| **egui + eframe 0.38.1** | [即时模式界面和桌面框架](https://github.com/emilk/egui)支持两个平台，有[输入法事件](https://docs.rs/egui/latest/egui/enum.ImeEvent.html)和[字体回退](https://docs.rs/egui/latest/egui/struct.FontDefinitions.html)。 | 适合快速试做日志、状态面板和配置工具。需比较长表单焦点、菜单唤醒及空闲开销。该版 eframe [最低 Rust 版本为 1.95](https://docs.rs/crate/eframe/latest/source/Cargo.toml)。 |
| **GPUI + GPUI Component** | [GPUI](https://gpui.rs/) 支持桌面平台与系统输入法。[GPUI Kit](https://github.com/longbridge/gpui-kit) 的 [gpui-component](https://docs.rs/gpui-component/latest/gpui_component/) 提供表单、输入和表格。 | 对控件完成度要求较高时优先对照。只选 Rust 组件层。[GPUI 0.3.0](https://docs.rs/gpui/latest/gpui/) 明示仍可能发生破坏性变更，且不保证最低编译器版本。 |
| **Winio** | [官方仓库](https://github.com/compio-rs/winio)列出 macOS AppKit、Windows Win32 等后端，[控件目录](https://docs.rs/winio/latest/winio/widgets/index.html)提供文本框、下拉框和列表。 | 适合优先使用系统原生控件的方案。需要验证两端复杂表单的行为、外观差异与托盘集成。 |
| **Slint** | [覆盖 macOS 和 Windows](https://docs.slint.dev/latest/docs/slint/guide/platforms/desktop/general/)。[Rust 接口](https://docs.rs/slint/latest/slint/)允许在宏中内嵌或单独编译 Slint 标记。 | 如果要求界面本身也只写 Rust 语法，暂不列入首选。 |

## 与现有工程的边界

- [当前客户端](../../summer-client/Cargo.toml)声明 Rust 1.84，[服务端构建](../../summer-manage-server/build.gradle.kts)会编译同一工程中的文件辅助程序。建议桌面界面单列 Cargo 包，按路径引用核心库，确保 CLI、容器和服务端辅助程序的构建不引入图形依赖。独立构建不改变统一客户端交付方式。
- [现有菜单](../../summer-client/macos/Connections.swift)读取本地配置、状态及进程锁。建议先保留可用菜单，用它打开 Rust 窗口原型，验证后再替换。若使用 [tray-icon](https://docs.rs/tray-icon/latest/tray_icon/)，macOS 要在主线程事件循环已经运行后创建图标，Windows 要保证图标所在线程有事件循环。文件和目录选择可试用 [rfd](https://docs.rs/rfd/latest/rfd/)。
- [文件访问](../../summer-client/src/local.rs)、[进程通信](../../summer-client/src/codex.rs)和[账号存储](../../summer-client/src/oauth.rs)仍有平台差异。Windows 首个界面原型可先使用模拟数据。完整验收另需 Windows 文件授权、进程、自启和凭据适配，以及 [ECS 对远端路径的识别](../../summer-manage-server/src/main/java/com/abluepoint/summer/sample/development/ExecutionProjects.java)。

## 原型验收

在两套系统上用同一份虚拟连接列表验证中文拼音组合输入、候选位置、回车选词、Tab 焦点、密码遮蔽、中文与空格目录、多显示器缩放。用同一套任务分别记录安装包增量、仅托盘时的常驻内存及 CPU、首次打开耗时、展示日志时的响应速度。最后确认关闭窗口、退出菜单、停止指定连接三者互相独立。完成这些测试后再决定框架。
