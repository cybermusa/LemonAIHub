# Lemon AI Hub (Android Multi-AI WebView App)

## Features
- **4 Simultaneous Live WebViews:** ChatGPT, Claude, Gemini, and DeepSeek all stay loaded and running concurrently in RAM (`View.INVISIBLE` keeps background streaming active with zero page reloads).
- **Direct Official Login:** Log in directly with email/password inside each official site. Cookies and DOM storage persist automatically.
- **Unified Prompt Broadcast:** Write one prompt in the bottom bar and dispatch it simultaneously to all 4 AIs (or toggle off to send only to the active tab).
- **Full File Upload Support (Video, Photo, ZIP, PDF, Any File):**
  - Attach files from the bottom unified bar to broadcast to all 4 AIs at once.
  - Native `onShowFileChooser` (`*/*` with multi-select) also works directly inside each AI website's own upload button.
- **Lemon Green Theme & System Default Font:** Material 3 Lemon Green UI that automatically uses your phone's default system font.
- **Customizable URLs:** Tap the Settings gear icon in the top bar to change any of the 4 AI names or URLs anytime.

## Build APK
- **GitHub Actions:** Upload these project files to a GitHub repository. The included `.github/workflows/build.yml` workflow will automatically build `app-debug.apk`.
- **Android Studio:** Open the extracted folder in Android Studio and click **Build > Build APK(s)**.
