# TGBubble（TG 悬浮气泡）

把微信 / QQ / 企业微信 / 钉钉 / 飞书的消息做成 Telegram 式头像悬浮气泡的 LSPosed 模块 + Android 应用。消息到达时冒出头像气泡和黄色预览，预览约 3 秒后收起、图标完全收回；点气泡展开会话看历史、原地回复，不跳回原应用。

当前版本：**12.2**（versionCode 109）

## 功能

- 抓取通知消息，按会话冒泡（活跃气泡上限 10），撤掉原通知、隐藏状态栏重复图标
- 黄色预览每条都出，约 3 秒收起；图标随后完全收回，新消息再冒出
- 展开会话：消息历史、新消息自动更新、原地回复
- 微信回复：优先进程内直发（针对微信 8.0.79 谷歌版），失败回退车载回复通道；收到回执确认才记历史，避免假成功
- 保活：前台服务、开机/覆盖安装恢复、通知监听断开自动重绑
- 主界面状态栏与诊断日志（日志查看/复制/清空、重启系统界面/微信/QQ）

## 环境要求

- Android 16 / HyperOS 3.0.4（小米 13 Pro 真机开发验证；其他机型/系统未验证）
- LSPosed 2.2.3（API 102），作用域需勾选：系统界面、系统框架（android）、微信、QQ 等目标应用（清单 `xposedscope` 已声明，含 `miui.systemui.plugin`）
- 通知使用权授权；建议电池无限制 + 自启动，避免被系统杀掉
- 微信直发接口按微信 8.0.79 谷歌版写死，微信升级后可能失效（会自动回退车载通道）

## 安装

1. 安装 APK（见 Releases，或自行构建）。
2. 在 LSPosed 中启用模块并勾选上述作用域。
3. 重启系统界面和微信（主界面有对应按钮），或重启手机。
4. 打开应用，按主界面引导授予通知使用权、电池无限制和自启动。

## 构建

工程是纯 Java，无第三方运行时依赖；Xposed API 仅编译期使用（`app/libs/xposed-stub.jar`，源码桩在 `xposed-stub/`）。

方式一：Android Studio / Gradle 打开根目录构建（compileSdk 36，minSdk 26）。

方式二：手动脚本（aapt2 + javac + d8 + zipalign + apksigner），需自备 JDK 17+、Android build-tools 和 android.jar：

```bash
export JAVA_HOME=/path/to/jdk
export BUILD_TOOLS=/path/to/build-tools
export ANDROID_JAR=/path/to/android.jar
export KS_PASS='你的签名口令'   # 首次构建自动生成 tgbubble-release.jks，请妥善保管
./build.sh
```

签名钥匙和口令不在仓库内，请勿提交自己的钥匙文件（已在 `.gitignore` 中忽略）。

## 说明与风险

- 本应用无 INTERNET 权限，通知内容仅在本机处理。
- 模块会钩系统界面气泡逻辑和微信发送接口，系统/微信版本变化可能导致失效；使用前请自行评估账号与系统风险。
- 白屏（展开气泡偶发空白）是 HyperOS 气泡容器的已知问题，未完全消除。

## 许可证

GPL-3.0-or-later，见 [LICENSE](LICENSE)。第三方借鉴署名见 [NOTICE-GPL.md](NOTICE-GPL.md)（Bubble Notice、Telegram for Android，均为设计思路借鉴、Java 重新实现）。
