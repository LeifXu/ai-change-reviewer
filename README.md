# AI Change Reviewer

个人本地使用的 IntelliJ 平台插件，用来审阅外部 AI 工具（Codex CLI、Cursor Agent 等）改过的文件。核心保持与厂商无关：不接入任何模型，也不提供聊天功能。插件不会发布到 JetBrains Marketplace。

当前版本：**0.8.0**（浮动审阅条、行尾操作、词级高亮）。目标 IDE 是 **2026.3**（build `263`）的 GoLand、PyCharm 和 RustRover。目前只保证 Windows。WSL 路径和脚本还在，但是实验性的，暂不维护。插件可以开始一次捕获会话，在文件真正发生变化时记下捕获开始时的内容（含已有的未提交改动和未保存的编辑器缓冲），把每个文件的差异拆成 hunk。捕获期间，打开的编辑器给新增和修改的行加很淡的底色，并只在改过的词上加深；删除的基线文本仍是红色只读 inlay（不写进 Document）。每个 pending hunk 在第一行上方有一条紧凑工具条（上一个、下一个、Accept、Reject）。编辑器顶部用平台的 EditorNotification 显示 `Hunk N of M`、Previous、Next、Accept file 和 Reject file。文件级 Accept / Reject 在工具窗口的每个文件行上，Accept all / Reject all 在列表上方。Alt+Page Down / Alt+Page Up 在 pending hunk 之间移动，可以跨文件。Alt+Shift+Y 接受光标处的变更，Alt+Shift+N 拒绝它。其余审阅操作都可以在 Keymap 里绑定。工具窗口按文件卡片列出变更。外部工具改完一轮后，可以用回环 HTTP 通知插件；完成通知不会自己开始基线。一轮里没有新文件时，气球写 `Codex finished · no new changes`。设置里的 Enable animations 默认打开，单元测试和简化界面下动效是即时的。超过 1 MiB 的文本文件会在工具窗口显示 `too large to review`，不进入 diff。

- 插件 id：`dev.local.aichangereviewer`
- 目标 IDE：GoLand、PyCharm、RustRover 2026.3（`since-build` `263`，`until-build` `263.*`）。不覆盖 2026.2。
- 构建：Gradle 9.8.1、Kotlin 2.4.21、IntelliJ Platform Gradle Plugin 2.20.0、Java 25

## 环境要求

- **JDK 25**。编译、测试和沙箱 IDE 都按 IntelliJ Platform 2026.3 的字节码级别（Java 25）进行。
- Gradle Wrapper 已提交。本机若只有 JDK 21，Gradle 进程可以先在 JDK 21 上启动，Foojay toolchain resolver 会再下载 JDK 25 供编译和测试使用。建议直接安装 JDK 25，并把 `JAVA_HOME` 指到它。
- 网络需要能访问 Gradle Plugin Portal、Maven Central，以及 JetBrains IDE / 依赖仓库（首次构建会下载 GoLand 2026.3 与测试框架。`verifyPlugin` 还会下载 PyCharm 和 RustRover 的 2026.3 发行包）。

## 常用命令

在仓库根目录执行。

### 测试

```bash
./gradlew test
```

无界面运行 IntelliJ Platform 测试（`testFramework(TestFrameworkType.Platform)` + `BasePlatformTestCase`）。覆盖：

- 能从项目取到 `ReviewSessionService`，初始状态为 Idle
- `startCapture` / `stopCapture` 切换状态，重复调用保持当前状态
- Tools 菜单与工具窗口工具栏共用的 Start capture / Stop capture 动作会更新状态和启用条件
- 工具窗口在状态变化后刷新文案
- 基线包含捕获开始前已经存在的磁盘内容和未保存 Document 文本，这些内容本身不算会话变更
- IDE 内 Document 编辑、外部写入（捕获期间由插件自己刷新内容根，测试不另行调用 VFS refresh）、创建、删除、重命名和移动都会记成每个文件一条记录
- 项目内容根之外，以及 `.git`、`.idea`、`build`、`out`、`.gradle`、`node_modules`、`vendor` 下的文件被忽略
- 改回基线后，该文件从变更集合中消失
- 对同一文件的一串写入合并成一条记录
- Stop capture 卸下监听并冻结当时的记录
- 新增、删除、修改、多段 hunk、新建文件、删除文件，以及 CRLF / 行尾换行差异都会算出 hunk
- 无关编辑之后，未改动的 hunk id 保持不变，已接受或已拒绝的状态还在
- Accept 只推进基线，不写文件，该 hunk 不再处于 pending
- Reject 只回退选中的 hunk，其余 hunk 还在；回退是一条名为 “Reject AI change” 的可撤销命令
- 检测到变更后又改了该区域时，Reject 报冲突且不写文件
- Reject all 在第一个冲突处停下，并保留已经回退的 hunk
- 进度是已审阅 / 总数
- 拒绝新建文件的全部 hunk，且内容仍等于创建时记下的文本时，会通过 VFS 删除该文件。父目录留着。撤销命令恢复不了这次删除，用 Local History 找回。创建后又改过内容时会报冲突，不删除
- 拒绝已删除文件时，只有路径空着才恢复内容，否则报冲突
- 编辑器里，新增和修改的当前行有绿色范围高亮，删除的基线文本是红色 block inlay，inlay 不改变 Document 文本
- 接受或拒绝后，对应高亮和 inlay 消失；Stop capture 后编辑器标记清空
- 关闭其中一个编辑器只释放该编辑器的标记，同一文件的另一个编辑器还在
- 上一个 / 下一个按文件路径和偏移排序，能跨文件，进度文案是 `Review 当前/pending 总数`
- 全部审阅动作都已注册；光标处接受 / 拒绝作用在正确的 hunk 上，并沿用冲突检查；没有会话时这些动作禁用；默认快捷键与上表一致
- Reject 成功后调用 `FileDocumentManager.saveDocument` 把 Document 写到磁盘。命令仍是一条 “Reject AI change”。撤销之后 Document 回到拒绝前的文本，并变成未保存。保存失败（只读或被别的进程锁住）时给出明确通知，编辑器里保留已拒绝的文本。编辑器条正文仍是 `Review N/M`；只有 Document 确实未保存时才显示圆点，可访问名称里才有 `not saved`
- 回合 JSON：合法的 Codex `agent-turn-complete`（含多余字段）能解析；畸形 JSON、缺 `cwd`、`cwd` 不是字符串、空白 `cwd`、过大正文会被拒绝
- WSL 路径：`/mnt/c/...` 变成 `C:\...`，已知发行版下的 Linux 路径变成 `\\wsl$\<发行版>\...`
- 工作目录匹配：Windows 上忽略大小写并统一分隔符；`C:/Work/App` 不会匹配 `C:/Work/App2`
- 捕获进行中的回合会记到该会话的回合列表并出气球；没有捕获时不创建会话、不编造基线，文案含 `capture wasn't running`
- 短时间内的多条外部变更合并成一条气球；IDE 里打字不会触发外部变更通知；关掉该通知或自动开始捕获的默认值可测

### 启动沙箱 IDE

```bash
./gradlew runIde
```

Gradle 会准备一个带本插件的 GoLand 2026.3 沙箱并启动它。Linux 上解析到的是 Linux 安装包；打出来的插件 zip 不含本机原生库，可以装到 Windows 上的 GoLand、PyCharm 或 RustRover 2026.3。

打开项目后：

- 右侧工具窗口 **AI Change Reviewer**（也可从 View | Tool Windows 打开）
- 主菜单 **Tools | AI Change Reviewer**（分组里是全部审阅动作，见下方快捷键）
- 工具窗口标题是一行：状态芯片（Idle / Capturing）、`3 of 4 reviewed`，以及图标工具条（上一个、下一个、Accept all、Reject all、Start/Stop、更多）。会话 id 在标题提示里。Tools 菜单里的动作同样可以在 Keymap 里绑定
- 窗口内仍保留 **Reviewed: x/y**（已审阅 / 总数，含已接受和已拒绝），供界面状态读取
- 文件列表和 hunk 列表用分割条上下排列。文件行显示文件名、目录、`+N −M`，以及紧凑的接受、拒绝和 diff 图标。Hunk 行显示短预览和接受 / 拒绝图标。双击打开对应位置
- 更多菜单里有 Accept file、Reject file、Show diff 和 Open。文件级接受和拒绝也可以直接点在文件行上
- Open 用 `OpenFileDescriptor` 跳到该 hunk 所在行。Show diff 用平台的 `DiffManager.showDiff`，和编辑器里的 Show diff 是同一条路径
- Hunk 由公开 API `ComparisonManager.compareLines` 计算，策略是 `ComparisonPolicy.DEFAULT`，空白差异保留。比较前会把 `\r\n`、单独的 `\r` 和文件开头的 BOM 归一成编辑器使用的 `\n`，所以只换行或只多一个 BOM 不会变成 hunk。末尾换行仍是差异。id 是类型加上前后文本的 SHA-256 前 16 位，再加这段文本在文件里的出现序号。两边至少隔着一行没改的内容时，别处的编辑不会改变 id，已经接受或拒绝的状态还在。紧挨着的改动会合成一个 hunk。两段完全相同的文本共用签名，去掉前面一段后，后面那段的序号会变
- Accept 不写文件。Reject 只通过 Document 上的 `WriteCommandAction` 回退那一段，命令名为 “Reject AI change”，成功后调用 `FileDocumentManager.saveDocument`。撤销会把编辑器文本改回去，文件在磁盘上仍是拒绝后的内容，所以 Document 变为未保存。保存失败时通知原因，编辑器文本保持已拒绝的状态。编辑器条只在 Document 未保存时画圆点
- 新建文件的 hunk 全部拒绝，且当前内容仍等于会话记下的创建文本时，在同一条 “Reject AI change” 命令里 `VirtualFile.delete`。编辑器标签会先关掉。不删除目录。平台的撤销栈不会把这次删除还原，恢复路径是 Local History。内容已经和创建文本不一致时（例如用户又改过）报冲突，不删除
- 已删除文件只有在路径空闲时才会被恢复；路径上已经有文件则报冲突，不覆盖

### 编辑器里的审阅

捕获进行中，并且该文件还有 pending hunk 时：

- 新增行用很淡的方案绿色，修改行用很淡的蓝色。改过的词再用 `ComparisonManager.compareWords` 加深。行号槽是 3px 圆角条：新增绿、修改蓝、删除是红色小楔形
- 删除、修改的基线文本用 `InlayModel.addBlockElement` 画在对应位置上方：编辑器正常文字色，浅红色背景，删掉的词再加深，没有删除线。颜色优先取配色方案的 `DiffColors.DIFF_DELETED`；方案色是灰色或缺失时用浅红色回退（浅色 `0xF6E6E4`，深色 `0x3E2E2E`）。这些字只存在于 inlay 的渲染器里，不会 `replaceString` 进 Document
- 光标或指针所在的 hunk 用 `addAfterLineEndElement` 把 Accept / Reject 放在第一行行尾，不增加行高。未聚焦的 hunk 宽度为 1，只留槽标记。点击和对应的快捷键动作都走 `ReviewOperations`，再进入 `ReviewSessionService` 的 accept / reject，冲突提示和 “Reject AI change” 撤销名都不变。Show diff 留在工具窗口
- 编辑器顶部是平台的 `EditorNotificationPanel`，只在该文件还有 pending hunk 时出现，文案是 `Hunk N of M`，加上 Previous、Next、Accept file、Reject file。N 按全部 pending hunk 的路径和偏移排序。它和工具窗口的 `3 of 8 reviewed` 不是同一个数。没有再往编辑器分层面板上挂浮动组件。
- **Next change** 是 Alt+Page Down，**Previous change** 是 Alt+Page Up。Alt+Shift+Up / Down 已经是“上移 / 下移当前行”，所以没有占用。到最后一个再 Next 会回到第一个
- 标记跟着会话重算更新。接受、拒绝，或该文件不再有 pending hunk 时清掉。Stop capture 后编辑器标记和通知条都去掉；工具窗口仍保留这次会话的列表
- 编辑器关闭时卸下该编辑器的 highlighter 和 inlay。工程关闭时宿主 `Disposable` 一起释放

### 快捷键

每个审阅操作都是一个 `AnAction`，挂在 **Tools | AI Change Reviewer** 分组下。因此它们会出现在 **Settings | Keymap** 的 **AI Change Reviewer** 分组里，也能在 Find Action 里搜到。

重新绑定：打开 **Settings | Keymap**，搜索 `AI Change Reviewer`，在对应动作上添加或改掉快捷键。

默认只注册在 keymap `$default` 上。GoLand 2026.2.3 和 IntelliJ IDEA 2026.2.3 都没有单独的 `Windows.xml`。Windows 上使用的默认键位就是 `$default`（界面里的名称是 Windows）。下面的冲突检查覆盖了这两份 IDE 的 `keymaps/$default.xml`，以及各插件注册到 keymap `$default` 的快捷键。快捷键本身没有改。这份冲突检查是在 2026.2.3 上做的，没有在 2026.3 上重跑。

| 动作 | Action id | 默认快捷键 |
| --- | --- | --- |
| Start capture | `dev.local.aichangereviewer.actions.StartCapture` | 未绑定 |
| Stop capture | `dev.local.aichangereviewer.actions.StopCapture` | 未绑定 |
| Accept change at caret | `dev.local.aichangereviewer.actions.AcceptChangeAtCaret` | Alt+Shift+Y |
| Reject change at caret | `dev.local.aichangereviewer.actions.RejectChangeAtCaret` | Alt+Shift+N |
| Show diff for change at caret | `dev.local.aichangereviewer.actions.ShowDiffAtCaret` | 未绑定 |
| Accept file | `dev.local.aichangereviewer.actions.AcceptFile` | 未绑定 |
| Reject file | `dev.local.aichangereviewer.actions.RejectFile` | 未绑定 |
| Accept all in session | `dev.local.aichangereviewer.actions.AcceptSession` | 未绑定 |
| Reject all in session | `dev.local.aichangereviewer.actions.RejectSession` | 未绑定 |
| Previous change | `dev.local.aichangereviewer.actions.PreviousChange` | Alt+Page Up |
| Next change | `dev.local.aichangereviewer.actions.NextChange` | Alt+Page Down |
| Open review tool window | `dev.local.aichangereviewer.actions.OpenReviewToolWindow` | 未绑定 |

Accept / Reject at caret 作用在光标所在的 pending hunk 上；光标不在任何 hunk 里时，用当前编辑器里离光标最近的 pending hunk。没有捕获会话，或当前文件没有 pending hunk 时，动作禁用。

冲突检查结果：

- `Ctrl+Alt+Y` 已被 **Synchronize** 占用，不能作为 Accept 的默认键。
- `Ctrl+Alt+N` 已被 **Inline** 占用，同时 **Git.CreateNewBranch** 和 **Git.New.Branch.In.Log** 也使用它，不能作为 Reject 的默认键。
- `Alt+Shift+Y` 和 `Alt+Shift+N` 在上述 `$default` 里没有被占用，所以 Accept change at caret 用 Alt+Shift+Y，Reject change at caret 用 Alt+Shift+N。
- Alt+Page Down 在 `$default` 里同时还绑着 **Focus Status Bar**，Alt+Page Up 同时还绑着 **Focus Main Toolbar**（GoLand 与 IDEA 2026.2 都是如此）。Next / Previous 仍按原要求保留这两个键。如果按键时进了状态栏或主工具栏，在 Keymap 里改掉其中一方即可。

Tools 菜单里是上表的全部动作。工具窗口顶部工具栏仍只有 Start capture 和 Stop capture。

Start capture 只登记会话并挂上监听，不会先读完整棵项目。某个文件第一次即将变化时，才把它当时的内容记为基线。捕获期间，插件用 `LocalFileSystem.addRootsToWatch` 监听各内容根，并大约每秒异步调用一次 `VfsUtil.markDirty` + `RefreshQueue.refresh`（只覆盖内容根，不在 EDT 上读文件内容）。窗口重新激活时也会刷一次。Stop capture 卸下监听、取消计时器并 `removeWatchedRoots`，工具窗口仍保留这次会话的文件列表。

这个刷新是因为 2026.2 的原生 fsnotifier 虽然能看到磁盘写入，但 IDE 要等到窗口激活，或大约 15 秒的后台同步，才会把脏路径变成 VFS 事件。焦点一直留在 IDE 里时，`echo >> file` 不会在几秒内出现。

**Windows / WSL（未在本环境验证）。** fsnotifier 经常把 `\\wsl$` 和 `\\wsl.localhost` 路径标成不可监听。周期刷新不依赖这次监听是否成功，所以这类项目仍应在一个刷新间隔内看到外部写入；Windows 本机盘上的 inotify 等价物（ReadDirectoryChanges）行为也没有在这里跑过。

### 仅用于界面预览的免费沙箱

`runIde` 启动 GoLand 2026.3。编译和单元测试用这份 GoLand；`verifyPlugin` 再按 GoLand、PyCharm、RustRover 的 2026.3 发行包做二进制兼容检查。GoLand 会要求许可证。

2025.3（build 253）起，JetBrains 不再单独发布 IntelliJ IDEA Community。同一 build 线里不需要许可证的 IDE 是统一发行的 IntelliJ IDEA。`intellijPlatformTesting.runIde` 注册了预览任务，只改沙箱，不改主依赖：

```bash
./gradlew runIdePreview
```

它使用 `IntelliJPlatformType.IntellijIdea`、版本 `2026.3`。官方说明里，统一发行版的核心功能免费，不需要授权或激活。上一次在本机启动并核对「没有许可证对话框」是 IntelliJ IDEA 2026.2.3（build `IU-262.10968.63`），这次没有在 2026.3 上重跑 `runIdePreview`。

`test` 和 `buildPlugin` 针对构建脚本里的 GoLand 2026.3。`verifyPlugin` 针对 GoLand、PyCharm、RustRover 的 2026.3 发行包。

### 调试

调试沙箱 IDE，而不是调试 Gradle 进程：

```bash
./gradlew runIde --debug-jvm
```

进程会在 `5005` 端口等待调试器（JDWP，挂起直到连上）。在 IDE 里新建 Remote JVM Debug，主机 `localhost`，端口 `5005`。

在已打开本工程的 IDE 中，也可以直接 Debug Gradle 任务 `runIde`（不要用会暂停 Gradle 守护进程的 `org.gradle.debug`）。

### 打包

```bash
./gradlew buildPlugin
```

zip 位于 `build/distributions/`，当前文件名是 `ai-change-reviewer-0.8.0.zip`。

结构检查：

```bash
./gradlew verifyPluginStructure
./gradlew verifyPlugin
```

`verifyPlugin` 会下载 Plugin Verifier，并检查 GoLand、PyCharm、RustRover 的 2026.3 发行包。任务使用插件的默认失败级别（兼容性问题、内部 API、override-only API）。本插件只给本机安装，不需要签名，也不要执行 `publishPlugin`。

## 外部回合（M4）

外部工具改完文件之后，向 IDE 已有的内置 HTTP 服务发一条 POST，告诉插件“工作目录 X 里的一轮结束了”。插件自己不改 `~/.codex/config.toml`。下面的 `notify` 行要你自己加。

选回环 HTTP，而不是在 `.idea` 里放一个由 VFS 监视的投递文件：平台的 `BuiltInServerManager` 已经只绑在 `127.0.0.1`，Linux 上用 curl 就能打到；WSL2 的回环和 Windows 不是同一个网络命名空间，POSIX 脚本发现自己在 WSL 里就 `exec powershell.exe`，由 Windows 侧脚本向 Windows 的 `127.0.0.1` 发送。这样不用改 WSL 的网络模式，也不在非回环网卡上监听。投递文件在 WSL 和 Windows IDE 之间还要共享 IDE 的 system 目录，更容易漏掉一次写入。

### 入口

- 路径：`POST /ai-change-reviewer/turn`
- 只接受回环对端。非回环是 403，并且先于令牌检查。
- 请求头 `X-AI-Change-Reviewer-Token` 必须等于 IDE system 目录里的令牌。错误令牌是 401。空令牌一律拒绝。
- 正文是 JSON 对象。必填 `cwd`（非空字符串）。可选 `session_id` / `session-id` / `thread_id` / `thread-id`、`turn_id` / `turn-id`、`source`、`summary` / `last-assistant-message`、`wsl_distro` / `wsl-distro`。未知字段忽略。畸形 JSON、缺 `cwd`、正文超过 100 万字符都是 400。
- `type` 为 `agent-turn-complete` 或未写 `source` 时，来源按 `codex`。其它 `type` 且没有 `source` 时，用来源字符串本身。
- 令牌和端口写在 `<IDE system 目录>/ai-change-reviewer/endpoint.json`（`port`、`token`、`path`）。令牌是 32 字节随机数的十六进制，重启后复用。POSIX 上文件权限是属主读写。日志不打印令牌。
- 没有打开的项目对上 `cwd` 时返回 404。对上了且正在捕获返回 200 `ok`。对上了但没在捕获返回 200 `no-baseline`，并且不创建会话。

`cwd` 先按原样，再按 Windows 形式尝试：`/mnt/c/...` 变成 `C:\...`；载荷里带了 `wsl_distro` 时，其它绝对 Linux 路径变成 `\\wsl$\<发行版>\...`。没有发行版名时，`/tmp/app` 保持原样，避免在 Linux IDE 上把本机路径改写掉。匹配打开项目的 base path 或内容根，或者它们下面的目录。分隔符会先归一。只有 Windows 上忽略大小写。`C:/Work/App` 不会匹配 `C:/Work/App2`。多个项目都匹配时，用路径更长的那个。

### 基线规则

完成通知不是开始。

- 该项目已经在捕获：把这一轮记到会话上（时间、来源、`session_id`、`turn_id`、摘要、自上一轮以来 `lastChangedAt` 更新过的文件、这些文件上仍 pending 的 hunk 数）。工具窗口在有回合时显示一行小号的上一回合摘要。气球文案类似 `Codex finished · 2 files changed`。动作是 **Review**（打开工具窗口并打开第一个 pending hunk）和 **Dismiss**。
- 没有在捕获：不编造基线，不调用 Start capture。气球文案是 `Codex: can't review precisely, capture wasn't running.` 动作是 **Start capture** 和 **Dismiss**。Start capture 只开始之后的捕获，不会把已经写完的文件补成可精确审阅的变更。
- **没有** “Review against Git HEAD”。那会是第二条基线和另一套 diff，这一版明确不做。

### 其它通知

- 通知组沿用 `plugin.xml` 里的 `AI Change Reviewer`（`BALLOON`）。
- 同一个项目在约 800 毫秒内的多次文件变化或回合，更新这一条气球，不往上叠。
- 捕获期间，VFS 刷新带来的外部变更（没有回合信号也可以）会防抖通知：`External changes detected: N files`。IDE 里打字和保存不是 refresh，不会触发这条。
- 项目设置 **Settings | AI Change Reviewer**：
  - “Auto-start capture when the project opens”，默认关。
  - “Notify when external changes are detected during capture”，默认开。

### Codex 脚本

仓库 `scripts/` 里有三份，构建时也会放进插件 zip 的 `scripts/`：

| 文件 | 用途 |
| --- | --- |
| `notify-codex.ps1` | Windows 本机。脚本里仍保留 WSL 路径转换（`/mnt/<盘>/...` 到 `X:\...`，其它绝对 Linux 路径到 `\\wsl$\<发行版>\...`），这部分是实验性的，暂不维护。 |
| `notify-codex.sh` | Linux / macOS IDE。在 WSL 里会交给上面的 ps1；这条 WSL 路径是实验性的，暂不维护。 |
| `notify-codex.cmd` | 转给同目录的 ps1。Codex 的 JSON 含空格，更稳妥的是下面的 `powershell.exe -File` 行，而不是 `%*`。 |

你自己把下面一行加进 `~/.codex/config.toml`（把路径换成脚本的真实路径）。插件不会写这个文件。

Windows 上的 Codex，IDE 也在 Windows：

```toml
notify = ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "C:\\path\\to\\notify-codex.ps1"]
```

WSL 里的 Codex、IDE 在 Windows：实验性，暂不维护。脚本发现 WSL 后仍会调用 `powershell.exe`，不改 WSL 网络。需要时可以自己试：

```toml
notify = ["/path/to/notify-codex.sh"]
```

Linux 上的 Codex 和 IDE：

```toml
notify = ["/path/to/notify-codex.sh"]
```

需要 `python3` 和 `curl`。沙箱 IDE 的 system 目录不在 `~/.cache/JetBrains` 下时，先设：

```bash
export AI_CHANGE_REVIEWER_ENDPOINT="/path/to/system/ai-change-reviewer/endpoint.json"
```

Windows 上脚本默认在 `%LOCALAPPDATA%\JetBrains` 和 `%USERPROFILE%\.cache\JetBrains` 里找 `endpoint.json`。找不到就设置同一个环境变量，指向 IDE 写出来的那个文件。

本环境没有 Windows，也没有 WSL，所以这两条路径只做了 Kotlin 路径转换测试，以及脚本静态检查。装到你自己的机器之后，按文末报告里的步骤再跑一遍。

## 在 Windows 的 2026.3 IDE 中安装

可以装到 **GoLand**、**PyCharm** 或 **RustRover** 的 **2026.3**（build `263.*`）。`since-build` 为 `263`，`until-build` 为 `263.*`，2026.2 和 2026.4 都装不上。

1. 确认 IDE 是上述三个产品之一的 2026.3。
2. 把 `build/distributions` 里的 zip 拷到 Windows（保持 zip，不要解压）。
3. 打开 **Settings | Plugins**（设置 → 插件）。
4. 点击插件页齿轮图标，选择 **Install Plugin from Disk...**（从磁盘安装插件）。
5. 选中该 zip，确认安装。
6. 按提示重启 IDE。
7. 打开任意项目，从右侧工具窗口或 **Tools | AI Change Reviewer** 使用 Start capture / Stop capture。

未签名的本地插件在安装时可能出现确认提示，这是预期情况。

## 路线图

- **M0** 可运行的插件工程与测试入口：工具窗口、捕获会话状态、Start / Stop 动作。
- **M1** 文件快照与变更检测：Document / VFS 监听、排除规则、防抖、去重。基线包含捕获开始前已经存在的未提交改动。
- **M2** Diff 与按 hunk 审阅：行级 hunk、稳定 id、接受 / 拒绝、冲突时不写文件、工具窗口进度。
- **M3** 编辑器 UI：新增为绿色、删除为红色 inlay；行内接受或拒绝；上一个 / 下一个（Alt+Page Up / Alt+Page Down）。
- **M4** 外部回合信号：回环 HTTP 入口、Codex notify 脚本、按工作目录关联到已打开的项目。完成通知不是开始基线。目前只保证 Windows；WSL 脚本保留为实验性、暂不维护。
- **M5** 冲突、拒绝后自动保存、新建文件在安全检查通过后删除、过大文件提示、刷新与大文件 diff 的稳定性。目前只保证 Windows。

## Windows 手工验证

下面的步骤原先在 GoLand **2026.2.3**（build **262.10968.67**）上做过。插件现在的安装范围是 2026.3，这套手工步骤还没有在 2026.3 的 GoLand、PyCharm 或 RustRover 上重跑。插件 zip 用 `./gradlew buildPlugin` 生成，在 `build/distributions/ai-change-reviewer-0.8.0.zip`。不要解压。

1. **Settings | Plugins** → 齿轮 → **Install Plugin from Disk...**，选中该 zip，重启 GoLand。
2. 打开一个本地 Go 项目。右侧 **AI Change Reviewer**，点 **Start**。
3. 自己把下面一行加进 `%USERPROFILE%\.codex\config.toml`（路径换成脚本的真实路径）。插件不会写这个文件。

```toml
notify = ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "C:\\path\\to\\notify-codex.ps1"]
```

4. 在资源管理器里改一个已有文件，并新建一个文本文件。工具窗口应出现这两项。超过 1 MiB 的文本文件显示 **too large to review**，不进入 hunk 列表。
5. 让 Codex 完成一轮。气球文案类似 `Codex finished · 2 files changed`。点 **Review**。
6. 对已有文件的一个 hunk 点 **Reject**。磁盘内容应马上变成拒绝后的文本。Ctrl+Z 后编辑器回到拒绝前的文本，文件变为未保存。
7. 对新建文件点 **Reject file**。文件从磁盘消失，编辑器标签关掉，所在目录还在。Ctrl+Z 不会把文件还原。需要时用 **Local History** 恢复。
8. 在新建文件里再打一行字，然后 **Reject file**。应出现冲突通知，文件还在。
9. 停止捕获后再改文件，工具窗口不再增加变更。
