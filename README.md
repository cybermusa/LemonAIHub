<p align="center">
  <img src="docs/hero.png" alt="LimeAI: ChatGPT, Gemini, Claude and Muse in one Android app" width="100%">
</p>

<p align="center">
  <a href="https://github.com/cybermusa/LemonAIHub/releases/latest/download/LimeAI.apk"><img src="https://img.shields.io/badge/Download-LimeAI-B5D66B?style=for-the-badge&logo=android&logoColor=black" alt="Download LimeAI"></a>
  &nbsp;
  <a href="https://github.com/cybermusa/LemonAIHub/releases/latest"><img src="https://img.shields.io/github/v/release/cybermusa/LemonAIHub?style=for-the-badge&label=Version&color=171816" alt="Latest version"></a>
  &nbsp;
  <img src="https://img.shields.io/badge/Android-8.0%2B-171816?style=for-the-badge" alt="Android 8.0+">
</p>

<p align="center">
  <b>LimeAI</b> puts ChatGPT, Gemini, Claude and Muse behind one quiet chat screen.<br>
  Talk to one of them, or let them work on the same job, one after the other.
</p>

---

## Let them work as a team

Say who does what in your own words, in English or Bangla. Each AI gets the work of the one before it.

> *Build a habit tracker. ChatGPT plans, Gemini writes the code and Claude checks it.*

<p align="center">
  <img src="docs/team.png" alt="ChatGPT plans, Gemini writes the code, Claude checks it" width="100%">
</p>

The order stays for the rest of the chat until you say it differently. Teams for videos, apps and banners are ready to use, and you can make your own.

The AIs of a team also help each other:

- **They ask each other.** An AI that cannot make a picture asks another one for it, and the finished picture goes on to the one that needs it.
- **You see the plan first.** Ask for a motion graphics video, and Claude plans it scene by scene. The work goes on when you say yes. Claude chooses from 14 finished scene designs with three arrangements each and decides the words, the numbers and the colours, and Gemini writes the code. A scene can also be drawn freely. LimeAI runs every scene, takes pictures of it and shows them to Claude, so that mistakes are fixed before you see them.
- **A limit is no end.** When an AI reaches its message limit in the middle, another one goes on from there with everything that is done so far.

## Highlights

|  |  |
|---|---|
| **Your own accounts** | You sign in on the official sites inside the app. No API keys. |
| **Publish to your page** | Every finished video has an ID. Write it to post or schedule the video on your Facebook page. |
| **Several chats at once** | Start one, open another. Answers keep running while you do something else. |
| **Pictures and videos** | See them in the chat, play them, save them to your phone and share them. |
| **Code you can use** | Open a page or a picture right away, or take all files as a ZIP. |
| **Push to GitHub** | Send the code to your repository, follow the build and get the finished release. The app asks before it uploads. |
| **Projects** | Keep chats, files and instructions for one topic together. |
| **Voice** | Speak your message in Bangla, English and other languages. |
| **Read aloud, PDF and Word** | Listen to an answer, or save it as a document. |
| **Gallery** | The pictures, videos and files of all chats in one place. |
| **Share and widget** | Send things from other apps to LimeAI, or ask from your home screen. |
| **Backup** | Save your chats where you want and bring them back on a new phone. |
| **Light and dark** | One calm look that follows your phone, or your own choice. |

## Recap videos with your PC

Your own Windows computer can do the heavy video work. Send a video link in a Team chat and ask for a recap: Gemini looks for the best moments, Claude decides on up to 7 parts and writes their Hindi scripts, and the PC cuts a vertical video for each, with a quick Hindi voice, English captions and music. The parts arrive one by one and are saved on your phone.

1. On the PC, download [LimeAI-PC.zip](https://github.com/cybermusa/LemonAIHub/releases/latest/download/LimeAI-PC.zip), unpack it and run `Setup.bat`.
2. In the app, open Settings, then My PC, and type the address and code that the PC window shows.

The full guide is in [pc/GUIDE-bn.md](pc/GUIDE-bn.md) (Bangla) and [pc/README.md](pc/README.md). Use videos that you made or have permission to use.

## Post your videos on your Facebook page

1. In the app, open Settings, then Facebook page, and sign in.
2. Tap the name at the top and choose **Publish**. Your videos are listed with their IDs.
3. Write what to do, for example `482915 post` or `482915 schedule tomorrow 8pm` (Bangla works too).

Gemini makes a thumbnail with a headline and the part number for each recap video and saves it on your phone. Write an ID and `thumbnail` for a new one, or `all thumbnails` for the videos that have none.

The app writes an English caption and hashtags and posts the video on facebook.com as a reel, with its thumbnail, behind the chat. The first time it asks for the name of your page, and it only posts while Facebook is open as that page. Write `page` and a name to change it, `AI label on` for Facebook's AI label, and add `without thumbnail` to go through Meta Business Suite instead. When it cannot go on, it puts a picture of the page in the chat and waits for your word. Facebook does not permit programs to click through its site, and it may limit or close a page for that. Use it at your own risk.

## A look inside

<p align="center">
  <img src="docs/screens.png" alt="LimeAI screens: home, a picture, a video and code" width="100%">
</p>

## Get started

1. **[Download LimeAI.apk](https://github.com/cybermusa/LemonAIHub/releases/latest/download/LimeAI.apk)** on your phone and open it to install. Allow installing from your browser if Android asks.
2. Open LimeAI, then **AI accounts** in the side menu, and sign in to the ones you use. One is enough to start.
3. Write a message. Tap the name at the top to choose one AI, **Team** or **Publish**.

## Updates

LimeAI looks for a new version when it opens. Tap **Download Now** to install it. Your chats and settings stay.

## Privacy

- There is no LimeAI server. The app talks to the sites of the AIs, and to GitHub when you connect it.
- Your chats, sign-ins and GitHub access are kept on your phone. If Android's own backup is on, app data can be part of it. A backup file you make yourself goes only where you save it.
- What you write goes to the AIs you use, under their own terms and privacy rules.

## For developers

<details>
<summary><b>Build from source</b></summary>

Requirements: Android SDK 35, JDK 17 and Gradle 8.9.

```bash
git clone https://github.com/cybermusa/LemonAIHub.git
cd LemonAIHub
gradle assembleDebug
```

A local build does not have the private release key, so Android 9 and newer will not install it over a released copy.
</details>

<details>
<summary><b>Publishing a new version</b></summary>

Every push to `main` that changes the app builds the APK, signs it with the `LIMEAI_SIGNING` repository secret and publishes release `v3.0.<run number>`. Changes to this page and to `docs/` do not make a release.
</details>

<details>
<summary><b>Project structure</b></summary>

All of these are in `app/src/main/java/com/lemonai/hub`.

| File | What it does |
|---|---|
| `MainActivity.kt` | The chat screen and the work of the AIs |
| `JsOrchestratorEngine.kt` | Reads and writes on the pages of the AIs |
| `TeamOrder.kt` | Finds out from a message which AI does what |
| `Crew.kt` | How the AIs of a team ask each other for help and go on with unfinished work |
| `Film.kt`, `Screening.kt`, `lime-motion.js` | Videos that are made scene by scene, the look at them, and the motion kit that draws them |
| `MarkdownText.kt`, `ChatAdapter.kt` | Draw the answers |
| `Pictures.kt`, `Videos.kt`, `Files.kt`, `Storage.kt` | Pictures, videos and files on the phone |
| `GitHubSyncManager.kt`, `GitHubPublisher.kt` | GitHub sign-in, uploads and builds |
| `ProjectStore.kt`, `ProjectScreens.kt` | Projects |
| `VoiceInput.kt` | Voice typing |
| `AppUpdater.kt` | Updates from GitHub Releases |
</details>

---

<p align="center">
  <img src="docs/icon.png" width="64" alt="LimeAI icon"><br>
  <sub>LimeAI · four AIs, one calm chat</sub><br>
  <sub>An independent app. Not made or endorsed by OpenAI, Google, Anthropic or Meta.</sub>
</p>
