<div align="center">
  <img src="assets/brand/PadNote-128.png" alt="" width="64" height="64">
  <h1>PadNote</h1>
  <p><strong>Write, sketch, and work things out with AI on the same page.</strong></p>
  <p>An open-source notebook for tablets. Circle a question, ask the model you choose, and keep useful answers on the page.</p>
  <p>
    <a href="https://github.com/shiyan688/padnote/releases"><strong>Download Android and Windows packages</strong></a> ·
    <a href="ios/README.md">iPad source</a> ·
    <a href="README.md">中文</a>
  </p>
</div>

![PadNote concept art showing a hand-drawn curve, a blue circle, and annotations on a tablet](assets/brand/padnote-paper-hero.jpg)

*AI-generated cover illustration. The product screenshot below shows PadNote on a tablet.*

## Get started

Send a handwritten selection to DSH on Windows and place its plot on the original note. [Pairing and selection guide (Chinese)](docs/DSH_TABLET.md)

| Platform | How to get it |
| --- | --- |
| **Android tablet** | Download the APK from [GitHub Releases](https://github.com/shiyan688/padnote/releases). Open the sample note from the bookshelf to try writing, selecting, and exporting. |
| **iPad** | [Build with Xcode](ios/README.md) for iPadOS 17 or later. Currently available as source. |
| **Windows** | Download the Connection Assistant from [GitHub Releases](https://github.com/shiyan688/padnote/releases). Follow the [installation and pairing guide](desktop/connection-assistant/windows-setup/README-WINDOWS.md) when you want to send a task to a computer. |

The Android and Windows packages are in public beta. [Share feedback](FEEDBACK.md)

## From a handwritten question to a shareable note

1. **Put your thinking on the page.** Handwrite, sketch, or import a PDF and mark it up on your tablet.
2. **Circle what you want to discuss.** Configure a compatible model service and ask about a selected part of the page. Review the answer and keep the text you want in your note.
3. **Share the page or hand off the task.** Export a PDF for someone else to read. To continue on a computer, send the note and instructions to a paired Hermes agent on the same network that supports note tasks. Follow its progress, preview the result, and place supported text or images back on the page.

![Original handwritten function question in PadNote, captured on an Android tablet](docs/media/2026-10-31/real-handwriting-note.png)

*Original handwriting shared with the author’s permission.* The [30-second notebook tour](https://github.com/shiyan688/padnote/releases/download/v0.18.0-beta.24/PadNote-Learning-Tour-20261028.mp4) uses device screenshots and sample content. [Demo media notes](docs/media/2026-10-28/README.md)

<details>
<summary>See a graph from a computer agent placed on the page</summary>

![Second page of the Android note showing the manually imported y=x² graph](docs/media/2026-11-02/agent-graph-on-paper.png)

Hermes returned an SVG for a separate task. We rendered it as PNG, imported it through the Android image picker, and reopened the note. The y=x² graph illustrates that separate example. [See the SVG, original handwriting, and demo steps](docs/REAL_HANDWRITING_AGENT_DEMO.md)

</details>

## Models and computer connections

Notes are stored on the device by default. You choose a compatible AI service and confirm what content to send. Computer tasks require device pairing and approval. Results and attachments depend on the connected agent’s tools.

[Page selection and gestures](docs/AI_PAPER_SELECTION.md) · [PDF export and sharing](docs/BETA25_TESTING.md) · [Windows pairing guide](desktop/connection-assistant/windows-setup/README-WINDOWS.md) · [Agent tasks and files](BETA42_TESTING.md)

## Build from source

Android uses JDK 17, Android SDK Platform 35, and Build Tools 35.0.0.

```sh
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

[Build the iPad app](ios/README.md) · [Windows assistant source and build guide](desktop/connection-assistant/windows-setup/README-WINDOWS.md)

## License and feedback

Original Android and iPad client code is [MIT licensed](LICENSE). The video agent subproject uses Apache-2.0. [Licensing details](LICENSING.md) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Report an issue](https://github.com/shiyan688/padnote/issues)
