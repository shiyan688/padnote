<div align="center">
  <img src="assets/brand/PadNote-128.png" alt="" width="64" height="64">
  <h1>PadNote</h1>
  <p><strong>在同一页上手写、画图，和 AI 一起推敲。</strong></p>
  <p>面向平板的开源笔记。圈出一个疑问，问你选的模型，把有用的答案留在纸面。</p>
  <p>
    <a href="https://github.com/shiyan688/padnote/releases"><strong>下载 Android 与 Windows 助手</strong></a> ·
    <a href="ios/README.md">iPad 源码</a> ·
    <a href="README.en.md">English</a>
  </p>
</div>

![PadNote 概念图：平板纸面上的手绘曲线、蓝色圈选与批注](assets/brand/padnote-paper-hero.jpg)

*AI 生成的封面概念图。下方展示 PadNote 的实机画面。*

## 下载与上手

在平板上直接画函数。想检验一个猜想时，圈住那段笔记，把问题交给电脑上的 DSH；实验结论和图片可以在原笔记预览。只用 DSH 的 Windows 用户安装插件即可配对。[纸面绘图与 DSH 实验指南](docs/DSH_TABLET.md)

| 平台 | 获取方式 |
| --- | --- |
| **Android 平板** | 在 [GitHub Releases](https://github.com/shiyan688/padnote/releases) 下载 APK。安装后从书架打开示例笔记，试试书写、圈选和导出。 |
| **iPad** | [用 Xcode 构建](ios/README.md)，支持 iPadOS 17 及以上。目前以源码形式提供。 |
| **Windows** | 在 [GitHub Releases](https://github.com/shiyan688/padnote/releases) 下载电脑连接助手。需要把任务交给电脑时，按[安装和配对指引](desktop/connection-assistant/windows-setup/README-WINDOWS.md)连接。 |

Android 和 Windows 安装包目前为公开测试版。[如何反馈问题](FEEDBACK.md)

## 从手写问题到可分享的笔记

1. **写下你的思路。** 在平板上手写、画草图，或导入 PDF 做批注。
2. **圈出想讨论的部分。** 自行配置兼容的模型服务，用选中的纸面内容提问。看完回答，再选需要的文字放回笔记。
3. **把纸面发出去。** 导出 PDF 给同学或同事。需要在电脑上继续处理时，把材料和任务说明发给同一网络中已配对、支持笔记任务的 Hermes Agent。在任务详情跟踪进度、预览结果，按需把支持的文字和图片放回纸面。

![Android 平板实机截图：作者在 PadNote 中手写的函数题](docs/media/2026-10-31/real-handwriting-note.png)

*作者授权公开的原始手写页。* [观看 30 秒学习笔记导览](https://github.com/shiyan688/padnote/releases/download/v0.18.0-beta.24/PadNote-Learning-Tour-20261028.mp4)。导览使用实机截图与示例内容。[素材说明](docs/media/2026-10-28/README.md)

<details>
<summary>看看电脑 Agent 返回的图如何放进笔记</summary>

![Android 笔记第二页：手动导入的 y=x² 函数图](docs/media/2026-11-02/agent-graph-on-paper.png)

这张图来自 Hermes 对独立任务返回的 SVG。我们将它渲染为 PNG，再通过 Android 图片选择器手动导入并重开笔记。图中的 y=x² 对应独立示例。[查看 SVG、原始笔迹和演示步骤](docs/REAL_HANDWRITING_AGENT_DEMO.md)

</details>

## 模型与电脑连接

笔记默认保存在设备上。调用 AI 时，由你选择兼容的模型服务并确认发送的内容。将任务交给电脑需要先配对和批准设备，任务和附件取决于所连接 Agent 的能力。

[纸面选区与手势](docs/AI_PAPER_SELECTION.md) · [PDF 导出与分享](docs/BETA25_TESTING.md) · [Windows 配对指引](desktop/connection-assistant/windows-setup/README-WINDOWS.md) · [Agent 任务与文件](BETA42_TESTING.md)

## 从源码构建

Android 使用 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。

```sh
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

[iPad 构建说明](ios/README.md) · [Windows 助手源码与构建](desktop/connection-assistant/windows-setup/README-WINDOWS.md)

## 许可与反馈

Android 与 iPad 自研客户端采用 [MIT](LICENSE)。视频 Agent 子项目采用 Apache-2.0。[许可范围](LICENSING.md) · [第三方声明](THIRD_PARTY_NOTICES.md) · [提交问题](https://github.com/shiyan688/padnote/issues)
