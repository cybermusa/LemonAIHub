# LimeAI v2.0 (Unified Multi-AI Orchestrator for Android)

## What is New in v2.0
- **Clean Single-Chat Interface:** Only your clean Lemon Green LimeAI chat is visible on screen. All 4 official AI engines (ChatGPT, Gemini, Claude, DeepSeek) stay alive in RAM underneath and can be opened anytime from the top-right 3-dot menu for login or live monitoring.
- **Fixed Edge-to-Edge Status Bar & Keyboard Insets:** Proper Android 15 `WindowInsetsCompat` padding so the top bar never touches the network/clock icons and the bottom input bar rises cleanly with the keyboard.
- **Autonomous Multi-AI Team Pipeline:**
  1. ChatGPT creates the implementation plan.
  2. Gemini (auto-selecting your configured model keyword such as `Neon`) writes the complete code.
  3. Claude audits the code for bugs or improvements.
  4. If Claude flags `NEEDS_FIX`, Gemini automatically rewrites the upgraded code.
  5. LimeAI packages all generated code files into a `.zip` saved in `Downloads/LimeAI/` with a one-tap Open/Share card right inside the chat bubble.
- **Full Media & ZIP Upload:** Attach photos, videos, ZIP files, or any document directly from the chat bar or inside any AI engine.
