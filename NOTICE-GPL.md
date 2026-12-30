# 第三方借鉴署名 / Third-party attribution

本项目 6.5 起借鉴以下开源项目的设计思路（未复制其 Kotlin/Compose 代码，均为 Java 重新实现）：

- Bubble Notice (io.github.gracethings.bubblenotice)
  Copyright (C) 2026 Grace Chan <velviagris@outlook.com>
  Licensed under GNU General Public License v3.0 or later.
  https://github.com/GraceThings/bubble-notice-android
  借鉴点：BubbleMetadata 气泡方案、原通知快捷动作（含 RemoteInput）继承、
  会话去重、气泡容量淘汰、跳过通话/全屏通知、无头像时沿用上次头像的合并策略。

- Telegram for Android (org.telegram.messenger)
  Licensed under GNU General Public License v2.0 or later.
  https://github.com/DrKLO/Telegram
  借鉴点：BubbleMetadata 标志位（autoExpand=false、suppressNotification=false、
  期望高度 640dp）、conversation shortcut + Person + locusId 绑定、
  气泡 Intent 唯一 action、固定 tag 按会话覆盖通知。

因借鉴 GPL 项目设计，本源码包按 GPL-3.0-or-later 分发。
