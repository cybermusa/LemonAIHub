# LimeAI PC

The part of LimeAI that runs on your Windows computer and does the heavy video work. The phone and the AIs decide, the computer downloads, looks, cuts and renders.

1. Run `Setup.bat` once. It puts Python, ffmpeg and yt-dlp into this folder and starts the program with Windows from then on.
2. In the app: Settings, then My PC. Type the address and code from the window.

`music/` holds your songs (a mood in the name, such as `tense1.mp3`, gets it chosen), `inbox/` videos that are on the PC already, and `data/` the work, the certificate and the settings.

The program listens on port 8765 with its own certificate. A phone has to pair with the code first, and remembers that certificate. Use videos that you made or have permission to use.

Bangla guide: [GUIDE-bn.md](GUIDE-bn.md).
