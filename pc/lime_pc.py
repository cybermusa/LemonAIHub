#!/usr/bin/env python3
"""LimeAI PC: the computer that does the heavy video work for the LimeAI app.

The app on the phone sends a link or a video. This program downloads it, makes small pictures
and sound parts that an AI can look at, and later cuts the video by the plan of the AI,
with voice, captions and music.
"""
import base64
import ctypes
import datetime
import hashlib
import hmac
import io
import json
import os
import queue
import random
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import wave
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

VERSION = 8
# Where newer versions of this program come from.
RELEASE = "https://github.com/cybermusa/LemonAIHub/releases/latest/download/LimeAI-PC.zip"
SPEED = 1.2          # the narrator talks this much faster than the voice was made, unless the app says else
GROUP = 150          # lines that one voice request speaks: a whole part, since the free use counts requests
SHORTEST, LONGEST = 115, 178   # seconds that a video with a narrator lasts
SLOWEST = 1.0        # the voice is never slowed below the way it was made
BREATH = 0.6         # the longest pause added after a line of a video that is too short
HERE = Path(__file__).resolve().parent
HOME = Path(os.environ.get("LIME_PC_HOME") or HERE / "data")
PORT = int(os.environ.get("LIME_PC_PORT") or 8765)
JOBS = HOME / "jobs"
MUSIC = HERE / "music"
INBOX = HERE / "inbox"
CHUNK = 600          # seconds of the video that one AI message looks at
ACROSS, DOWN = 4, 5  # pictures on one sheet
EVERY = 10           # seconds between two pictures of a long video
VIDEO_TYPES = {".mp4", ".mkv", ".mov", ".webm", ".m4v", ".avi"}
AUDIO_TYPES = {".wav", ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".webm", ".mp4", ".flac"}
NAME = re.compile(r"^[A-Za-z0-9_][A-Za-z0-9_.-]{0,80}$")
WINDOWS = os.name == "nt"


class Fail(Exception):
    """Something that the user can read."""


def tool(name):
    """A program that lies in the folder "tools" beside this file, or is installed."""
    own = HERE / "tools" / (name + (".exe" if WINDOWS else ""))
    return str(own) if own.exists() else shutil.which(name)


def read_json(path, default):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return default


def write_json(path, value):
    part = path.with_suffix(".part")
    part.write_text(json.dumps(value, ensure_ascii=False, indent=1), encoding="utf-8")
    os.replace(part, path)


# ------------------------------------------------------------------ jobs

class Job:
    def __init__(self, folder):
        self.folder = folder
        self.id = folder.name
        self.lock = threading.Lock()
        self.proc = None
        self.stopped = False
        self.data = read_json(folder / "job.json", {})

    def set(self, **changes):
        with self.lock:
            self.data.update(changes)
            write_json(self.folder / "job.json", self.data)

    def view(self):
        with self.lock:
            return dict(self.data, id=self.id)

    def source(self):
        found = [p for p in self.folder.glob("source.*") if p.suffix.lower() in VIDEO_TYPES]
        if not found:
            raise Fail("The video is not on the PC.")
        return found[0]

    def run(self, args, what, keep_output=False):
        """Runs a program in the folder of the job, so that no file needs a full path in a filter."""
        if self.stopped:
            raise Fail("Stopped.")
        log = self.folder / "last-command.log"
        with open(log, "wb") as out:
            self.proc = subprocess.Popen(
                [str(a) for a in args], cwd=self.folder, stdin=subprocess.DEVNULL,
                stdout=out, stderr=subprocess.STDOUT,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
            )
            code = self.proc.wait()
        self.proc = None
        if self.stopped:
            raise Fail("Stopped.")
        text = log.read_bytes().decode("utf-8", "replace")
        if code != 0:
            lines = [line.strip() for line in text.splitlines() if line.strip()]
            errors = [line for line in lines if "error" in line.lower()] or lines
            raise Fail(f"{what} did not work: {' | '.join(errors[-3:])[:400]}")
        return text if keep_output else ""

    def ffmpeg(self, args, what, keep_output=False):
        level = "info" if keep_output else "error"
        return self.run([tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-loglevel", level] + args, what, keep_output)

    def stop(self):
        self.stopped = True
        proc = self.proc
        if proc:
            proc.kill()


def probe(path):
    out = subprocess.run(
        [tool("ffprobe"), "-v", "error", "-show_entries", "format=duration:stream=codec_type,width,height", "-of", "json", str(path)],
        capture_output=True, timeout=120, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
    )
    try:
        info = json.loads(out.stdout)
        duration = float(info["format"]["duration"])
    except (ValueError, KeyError):
        raise Fail("This file is not a video or sound that can be read.")
    streams = info.get("streams", [])
    video = next((s for s in streams if s.get("codec_type") == "video"), None)
    return {
        "duration": round(duration, 3),
        "width": video.get("width", 0) if video else 0,
        "height": video.get("height", 0) if video else 0,
        "sound": any(s.get("codec_type") == "audio" for s in streams),
    }


def copy_font(job, wanted, name):
    for path in wanted:
        if Path(path).exists():
            shutil.copyfile(path, job.folder / name)
            return name
    return None


# ------------------------------------------------------------------ getting and looking

def download(job, url):
    ytdlp = [sys.executable, "-m", "yt_dlp"]
    deno = tool("deno")
    args = ytdlp + [
        "--no-playlist", "--no-progress", "--max-filesize", "6G",
        "-f", "bv*[height<=1080]+ba/b[height<=1080]/b", "--merge-output-format", "mp4",
        "--write-subs", "--write-auto-subs", "--sub-langs", "en,hi,bn", "--convert-subs", "srt",
        "--ffmpeg-location", tool("ffmpeg"), "--write-info-json", "-o", "source.%(ext)s",
    ]
    if deno:
        args += ["--js-runtimes", f"deno:{deno}"]
    try:
        job.run(args + ["--", url], "The download")
    except Fail:
        # Subtitles are refused now and then, and the video does not need them.
        if job.stopped:
            raise
        plain = [a for a in args if a not in ("--write-subs", "--write-auto-subs", "--sub-langs", "en,hi,bn", "--convert-subs", "srt")]
        job.run(plain + ["--", url], "The download")
    info = read_json(job.folder / "source.info.json", {})
    if info.get("title"):
        job.set(title=info["title"][:200])


def stamp_filter(job, offset):
    font = copy_font(job, ["C:/Windows/Fonts/arialbd.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
                           "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"], "stamp.ttf")
    if not font:
        return ""
    return (f",setpts=PTS+{offset}/TB,drawtext=fontfile={font}:text='%{{pts\\:hms}}':x=6:y=6:fontsize=22:"
            "fontcolor=white:box=1:boxcolor=black@0.75:boxborderw=5")


def prepare(job):
    """Makes what an AI can look at: sheets of pictures with their times, and the sound in small files."""
    source = job.source()
    info = probe(source)
    duration = info["duration"]
    if not info["width"]:
        raise Fail("This file has no picture.")
    if duration > 3 * 3600:
        raise Fail("The video is longer than three hours.")
    step = EVERY if duration > 600 else max(2, round(duration / 60, 2))
    out = job.folder / "look"
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir()
    count = max(1, int((duration + CHUNK - 1) // CHUNK))
    # A very short rest belongs to the part before it.
    if count > 1 and duration - (count - 1) * CHUNK < 60:
        count -= 1
    tall = info["height"] > info["width"]
    chunks = []
    for i in range(count):
        start = i * CHUNK
        length = duration - start if i == count - 1 else CHUNK
        job.set(state="preparing", message=f"Cutting the video into pieces for the AI: {i + 1} of {count}", progress=round(100 * i / count))
        width = 270 if tall else 384
        job.ffmpeg([
            "-ss", start, "-t", length, "-i", source.name, "-an", "-sn",
            "-vf", f"select='isnan(prev_selected_t)+gte(t-prev_selected_t\\,{step - 0.01})',scale={width}:-2{stamp_filter(job, start)},tile={ACROSS}x{DOWN}:padding=4:color=gray",
            "-fps_mode", "vfr", "-q:v", "4", f"look/pictures-{i + 1}-%02d.jpg",
        ], "Taking pictures of the video")
        files = sorted(p.name for p in out.glob(f"pictures-{i + 1}-*.jpg"))
        sound = None
        if info["sound"]:
            sound = f"sound-{i + 1}.m4a"
            job.ffmpeg(["-ss", start, "-t", length, "-i", source.name, "-vn", "-sn", "-ac", "1", "-ar", "16000",
                        "-c:a", "aac", "-b:a", "32k", f"look/{sound}"], "Taking the sound of the video")
        chunks.append({"start": start, "end": round(start + length, 2), "pictures": files, "sound": sound})
    subtitles = None
    found = sorted(job.folder.glob("source*.srt"), key=lambda p: [".en" not in p.name, ".hi" not in p.name, p.name])
    if found:
        shutil.copyfile(found[0], out / "subtitles.srt")
        subtitles = "subtitles.srt"
    job.set(state="ready", message="Ready for the plan", progress=100, duration=duration, width=info["width"],
            height=info["height"], sound=info["sound"], every=step, chunks=chunks, subtitles=subtitles)


# ------------------------------------------------------------------ the plan

def seconds(value):
    """83, 83.5, "1:23", "00:01:23.500" are all the same."""
    if isinstance(value, (int, float)):
        return float(value)
    total = 0.0
    for piece in str(value).strip().rstrip("s").replace(",", ".").split(":"):
        total = total * 60 + float(piece)
    return total


def checked_plan(plan, duration):
    """What the AI wrote, with every mistake named that it can correct."""
    if not isinstance(plan, dict) or not isinstance(plan.get("parts"), list) or not plan["parts"]:
        raise Fail('The plan needs "parts", a list with at least one part.')
    if len(plan["parts"]) > 20:
        raise Fail("The plan has more than 20 parts.")
    parts = []
    for n, part in enumerate(plan["parts"], 1):
        lines = part.get("lines") if isinstance(part, dict) else None
        if not isinstance(lines, list) or not lines:
            raise Fail(f'Part {n} needs "lines".')
        if len(lines) > 150:
            raise Fail(f"Part {n} has more than 150 lines.")
        good = []
        for i, line in enumerate(lines, 1):
            try:
                start = seconds(line["from"])
                end = seconds(line.get("to", start + 6))
            except (KeyError, TypeError, ValueError):
                raise Fail(f'Line {i} of part {n} needs "from" and "to" as times of the video.')
            if not 0 <= start < duration:
                raise Fail(f'Line {i} of part {n} starts at {line["from"]}, but the video has {int(duration)} seconds.')
            say = " ".join(str(line.get("say") or "").split())[:400]
            sub = " ".join(str(line.get("sub") or "").split())[:400]
            good.append({"say": say, "sub": sub, "from": round(start, 2), "to": round(min(max(end, start + 0.8), duration), 2)})
        number = part.get("number")
        number = number if isinstance(number, int) and 0 < number < 100 else n
        parts.append({"number": number, "title": " ".join(str(part.get("title") or "").split())[:60], "mood": str(part.get("mood") or "")[:30], "lines": good})
    return {"title": str(plan.get("title") or "")[:100], "captions": plan.get("captions") is not False, "parts": parts}


# ------------------------------------------------------------------ voice

def config():
    return read_json(HOME / "config.json", {})


def gemini(path, key, body=None):
    request = urllib.request.Request(
        "https://generativelanguage.googleapis.com/v1beta/" + path,
        data=None if body is None else json.dumps(body).encode(),
        headers={"x-goog-api-key": key, "Content-Type": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=600) as answer:
        return json.load(answer)


def speech_models(key):
    """The voices that this key offers, the best one for free use first."""
    wanted = config().get("voice_model")
    if wanted:
        return [wanted]
    names = [m["name"].split("/")[-1] for m in gemini("models?pageSize=200", key).get("models", [])
             if "tts" in m.get("name", "") and "generateContent" in m.get("supportedGenerationMethods", [])]
    if not names:
        raise Fail("This Gemini key offers no voice.")
    # The newest quick one: it has the most free requests.
    return sorted(names, key=lambda n: ("flash" in n, n), reverse=True)


USED_UP = "The free voice limit of Gemini is used up for now. Write \"continue\" later."


def speak(text, target, key, models, voice, job):
    """One sound file from Gemini, which answers with plain samples."""
    # The voice reads every word of the text aloud, so the text holds the story alone. How to tell it goes beside it.
    said = {"text": text, "speechMetadata": {"style": "A gripping Hindi drama storyteller at a normal speaking pace, "
                                                     "with a clear pause of one second between the paragraphs"}}
    body = {
        "contents": [{"parts": [said]}],
        "generationConfig": {"responseModalities": ["AUDIO"], "speechConfig": {"voiceConfig": {"prebuiltVoiceConfig": {"voiceName": voice}}}},
    }
    data = None
    for model in models:
        limited = False
        for attempt in range(4):
            if job.stopped:
                raise Fail("Stopped.")
            try:
                data = gemini(f"models/{model}:generateContent", key, body)["candidates"][0]["content"]["parts"][0]["inlineData"]
                break
            except urllib.error.HTTPError as e:
                # An older voice does not know the place for the manner. It does without it.
                if e.code == 400 and said.pop("speechMetadata", None):
                    continue
                if e.code in (400, 401, 403):
                    if model != models[0]:
                        break
                    raise Fail("Gemini does not accept the API key.")
                limited = e.code == 429
                if attempt < 3:
                    time.sleep(20 if limited else 3)
            except (KeyError, IndexError, urllib.error.URLError, TimeoutError):
                time.sleep(3)
        if data:
            break
    if not data:
        raise Fail(USED_UP if limited else "Gemini did not make the voice. Write \"continue\" to try again.")
    rate = int(next(iter(re.findall(r"rate=(\d+)", data.get("mimeType", ""))), 24000))
    part = target.with_suffix(".part")
    with wave.open(str(part), "wb") as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(base64.b64decode(data["data"]))
    os.replace(part, target)


def speed():
    try:
        return min(2.0, max(1.0, float(config().get("voice_speed") or SPEED)))
    except (TypeError, ValueError):
        return SPEED


def trimmed(job, source, target, start=None, length=None, pace=None):
    """The voice without the silence before and after it, so that a caption starts with the word."""
    cut = [] if start is None else ["-ss", start, "-t", length]
    quiet = "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.02"
    job.ffmpeg(cut + ["-i", source, "-vn", "-af", f"{quiet},areverse,{quiet},areverse,atempo={pace or speed()}", "-ar", "48000", "-ac", "2",
                      target], "Reading the voice")
    length = probe(job.folder / target)["duration"]
    if length < 0.15:
        raise Fail("A voice file is silent.")
    return length


def split_at_pauses(job, source, lines):
    """One voice for a whole part, cut where the speaker pauses near the end of each line."""
    total = probe(job.folder / source)["duration"]
    log = job.ffmpeg(["-i", source, "-vn", "-af", "silencedetect=noise=-35dB:d=0.18", "-f", "null", "-"],
                     "Reading the voice", keep_output=True)
    starts = [float(x) for x in re.findall(r"silence_start: (-?[\d.]+)", log)]
    ends = [float(x) for x in re.findall(r"silence_end: ([\d.]+)", log)]
    pauses = [((a + b) / 2, b - a) for a, b in zip(starts, ends) if a > 0.2 and b < total - 0.2]
    letters = [max(1, len(line["say"])) for line in lines]
    wanted = len(lines) - 1
    expected = [total * sum(letters[:i + 1]) / sum(letters) for i in range(wanted)]
    cuts = []
    if wanted and len(pauses) >= wanted:
        # The pauses between lines are the long ones, and they lie near where the letters say.
        def worth(i, p):
            return pauses[p][1] * 12 - abs(pauses[p][0] - expected[i])

        best = [{p: (worth(0, p), None) for p in range(len(pauses))}]
        for i in range(1, wanted):
            row, top = {}, None
            for p in range(1, len(pauses)):
                before = best[i - 1].get(p - 1)
                if before and (top is None or before[0] > top[0]):
                    top = (before[0], p - 1)
                if top:
                    row[p] = (top[0] + worth(i, p), top[1])
            best.append(row)
        p = max(best[-1], key=lambda k: best[-1][k][0])
        for i in range(wanted - 1, -1, -1):
            cuts.insert(0, pauses[p][0])
            p = best[i][p][1]
    elif wanted:
        cuts = expected
    edges = [0.0] + cuts + [total]
    return [(edges[i], max(0.2, edges[i + 1] - edges[i])) for i in range(len(lines))]


def find_voice(job, stem):
    found = [p for p in (job.folder / "voice").glob(stem + ".*") if p.suffix.lower() in AUDIO_TYPES]
    return found[0] if found else None


def voices(job, part, number, say, pace=None):
    """The voice file and its length for each line, or None where a line is silent."""
    lines = part["lines"]
    (job.folder / "voice").mkdir(exist_ok=True)
    done = [None] * len(lines)

    def use(i, source, start=None, length=None):
        target = f"work/v{number}-{i + 1}.wav"
        done[i] = (target, trimmed(job, source, target, start, length, pace))

    def use_parts(group, file):
        for i, (start, length) in zip(group, split_at_pauses(job, f"voice/{file.name}", [lines[i] for i in group])):
            use(i, f"voice/{file.name}", start, length)

    spoken = [i for i, line in enumerate(lines) if line["say"]]
    single = {i: find_voice(job, f"p{number}_l{i + 1}") for i in spoken}
    whole = find_voice(job, f"p{number}")
    key = config().get("gemini_key")
    if spoken and all(single.values()):
        for i in spoken:
            use(i, f"voice/{single[i].name}")
    elif spoken and whole:
        use_parts(spoken, whole)
    elif spoken and key:
        models, voice = None, config().get("voice_name") or "Charon"
        # A whole part in one request: the free use of Gemini counts requests.
        waiting = [spoken[i:i + GROUP] for i in range(0, len(spoken), GROUP)]
        g = 0
        while waiting:
            group = waiting.pop(0)
            text = "\n\n".join(lines[i]["say"] for i in group)
            g += 1
            say("Voice" if g == 1 and not waiting else f"Voice {g} of {g + len(waiting)}")
            target = job.folder / "voice" / f"g{number}_{g}.wav"
            stamp = target.with_suffix(".txt")
            if not target.exists() or read_json(stamp, "") != text:
                models = models or speech_models(key)
                speak(text, target, key, models, voice, job)
                write_json(stamp, text)
            # Nobody talks this fast: the voice stopped before the end. Two halves are each short enough.
            if len(group) > 10 and probe(target)["duration"] < len(text) / 30:
                half = len(group) // 2
                waiting[:0] = [group[:half], group[half:]]
                continue
            use_parts(group, target)
    return done


def silent_length(line):
    return min(15.0, max(1.5, line["to"] - line["from"]))


def lasts(part, voice, gap=0.0):
    """How long the video of this part will be."""
    return sum(v[1] + 0.1 + gap if v else silent_length(line) for line, v in zip(part["lines"], voice))


def fit(job, part, number, say, voice, duration):
    """Voices and a pause after each line that bring the video between two and three minutes."""
    spoken = [v for v in voice if v]
    if not spoken:
        return voice, 0.0
    total, speech = lasts(part, voice), sum(v[1] for v in spoken)
    rest = total - speech      # what stays as it is, however fast the narrator talks
    if total > LONGEST:
        pace, gap = min(2.0, speed() * speech / max(1.0, LONGEST - rest)), 0.0
    elif total < SHORTEST and duration >= LONGEST:
        # First breathing room between the lines, which leaves the voice as the user chose it.
        gap = min(BREATH, (SHORTEST - total) / len(spoken))
        if total + gap * len(spoken) >= SHORTEST - 0.5:
            return voice, gap
        pace = max(SLOWEST, speed() * speech / (SHORTEST - rest - gap * len(spoken)))
    else:
        return voice, 0.0
    # The voice files are there already, so this asks Gemini for nothing.
    return voices(job, part, number, say, pace), gap


# ------------------------------------------------------------------ captions

def pieces(text):
    """Short groups of words, as much as the eye takes at once."""
    out, group = [], []
    for word in text.split():
        if group and (len(group) >= 4 or len(" ".join(group + [word])) > 26):
            out.append(" ".join(group))
            group = []
        group.append(word)
    if group:
        out.append(" ".join(group))
    return out


def ass_time(t):
    cs = int(round(max(0, t) * 100))
    return f"{cs // 360000}:{cs // 6000 % 60:02d}:{cs // 100 % 60:02d}.{cs % 100:02d}"


def captions(path, text, spoken, length, title=""):
    font = "Nirmala UI" if WINDOWS else "Noto Sans Devanagari"
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: 1080
PlayResY: 1920
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Say,{font},82,&H00FFFFFF,&H00FFFFFF,&H00101010,&H80000000,-1,0,0,0,100,100,0,0,1,6,2,2,70,70,430,1
Style: Title,{font},68,&H0000E5FF,&H00FFFFFF,&H00101010,&H80000000,-1,0,0,0,100,100,0,0,1,6,2,8,70,70,170,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""

    def clean(s):
        return s.replace("\\", "").replace("{", "(").replace("}", ")")

    events = []
    if title:
        events.append(f"Dialogue: 0,{ass_time(0)},{ass_time(min(3.0, length))},Title,,0,0,0,,{clean(title)}")
    groups = pieces(text)
    total = sum(len(g) for g in groups) or 1
    at = 0.0
    for i, group in enumerate(groups):
        end = length if i == len(groups) - 1 else at + spoken * len(group) / total
        events.append(f"Dialogue: 0,{ass_time(at)},{ass_time(end)},Say,,0,0,0,,{{\\fscx88\\fscy88\\t(0,90,\\fscx100\\fscy100)}}{clean(group)}")
        at = end
    path.write_text(head + "\n".join(events) + "\n", encoding="utf-8")


# ------------------------------------------------------------------ the video

def picture_filter(width, height):
    if width / max(1, height) <= 0.7:
        return "[0:v]scale=1080:1920:force_original_aspect_ratio=increase,crop=1080:1920[p]"
    # A wide picture stays whole, in front of a soft copy that fills the rest.
    return ("[0:v]split[a][b];[a]scale=270:480:force_original_aspect_ratio=increase,crop=270:480,boxblur=8:2,"
            "scale=1080:1920,eq=brightness=-0.12[back];[b]scale=1080:-2[front];[back][front]overlay=0:(H-h)/2[p]")


def segment(job, source, info, line, voice, title, name, words=True, narrated=False, gap=0.0):
    """One line of the plan: its scene, exactly as long as its voice."""
    length = voice[1] + 0.1 + gap if voice else silent_length(line)
    length = round(round(length * 30) / 30, 4)
    start = max(0.0, min(line["from"], info["duration"] - length))
    text = (line["sub"] or line["say"]) if words else ""
    captions(job.folder / f"work/{name}.ass", text, voice[1] if voice else length, length, title)
    video = (picture_filter(info["width"], info["height"]) +
             f";[p]fps=30,tpad=stop_mode=clone:stop_duration={length},subtitles=work/{name}.ass,setsar=1,format=yuv420p[v]")
    inputs = ["-ss", start, "-t", length + 0.5, "-i", source.name]
    mix, count = [], 1
    if voice:
        inputs += ["-i", voice[0]]
        mix.append(f"[{count}:a]apad[voice]")
        count += 1
    # Where a narrator talks, nothing of what is said in the video may be heard.
    own = info["sound"] and not (voice or narrated)
    if own:
        mix.append("[0:a]aresample=48000,aformat=channel_layouts=stereo,apad[own]")
    if voice:
        mix.append("[voice]anull[a]")
    elif own:
        mix.append("[own]anull[a]")
    else:
        mix.append("anullsrc=r=48000:cl=stereo[a]")
    job.ffmpeg(inputs + [
        "-filter_complex", video + ";" + ";".join(mix), "-map", "[v]", "-map", "[a]", "-t", length,
        "-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-maxrate", "3500k", "-bufsize", "7000k", "-r", "30",
        "-c:a", "pcm_s16le", "-ar", "48000", "-ac", "2", f"work/{name}.mkv",
    ], "Cutting a scene")
    return length


def music_for(mood):
    if not MUSIC.is_dir():
        return None
    songs = [p for p in MUSIC.iterdir() if p.suffix.lower() in AUDIO_TYPES]
    if not songs:
        return None
    fitting = [p for p in songs if mood and mood.lower() in p.stem.lower()]
    return random.choice(fitting or songs)


def render(job, plan):
    source = job.source()
    info = probe(source)
    plan = checked_plan(plan, info["duration"])
    write_json(job.folder / "plan.json", plan)
    (job.folder / "out").mkdir(exist_ok=True)
    total = sum(len(p["lines"]) for p in plan["parts"])
    done = 0
    outputs, notes = [], []
    for count, part in enumerate(plan["parts"], 1):
        n = part["number"]
        work = job.folder / "work"
        shutil.rmtree(work, ignore_errors=True)
        work.mkdir()

        def say(what):
            job.set(state="rendering", message=f"Video {count}: {what}" if len(plan["parts"]) > 1 else what, progress=round(95 * done / total))

        say("Voice")
        voice = voices(job, part, n, say)
        if any(line["say"] for line in part["lines"]) and not any(voice):
            notes.append(f"Video {n} has no voice, because there is no voice file and no Gemini key.")
        voice, gap = fit(job, part, n, say, voice, info["duration"])
        if any(voice) and info["duration"] >= LONGEST and lasts(part, voice, gap) < SHORTEST - 5:
            notes.append(f'The script of part {n} was too short for two minutes. Write "part {n} again" for a longer one.')
        names = []
        for i, line in enumerate(part["lines"]):
            say(f"Scene {i + 1} of {len(part['lines'])}")
            name = f"s{i + 1:03d}"
            title = part["title"] if i == 0 else ""
            segment(job, source, info, line, voice[i], title, name, plan["captions"], any(voice), gap)
            names.append(name)
            done += 1
        say("Putting it together")
        (work / "list.txt").write_text("".join(f"file '{name}.mkv'\n" for name in names), encoding="utf-8")
        target = f"out/video-{n}.mp4"
        inputs = ["-f", "concat", "-safe", "0", "-i", "work/list.txt"]
        song = music_for(part["mood"])
        if song:
            shutil.copyfile(song, work / ("music" + song.suffix.lower()))
            inputs += ["-stream_loop", "-1", "-i", "work/music" + song.suffix.lower()]
            # The music gives way whenever someone speaks.
            sound = ("[0:a]asplit[s][key];[1:a]aresample=48000,aformat=channel_layouts=stereo,volume=0.22[m];"
                     "[m][key]sidechaincompress=threshold=0.03:ratio=8:attack=15:release=350[duck];"
                     "[s][duck]amix=inputs=2:duration=first:normalize=0,loudnorm=I=-15:TP=-1.5:LRA=11[a]")
        else:
            sound = "[0:a]loudnorm=I=-15:TP=-1.5:LRA=11[a]"
        job.ffmpeg(inputs + ["-filter_complex", sound, "-map", "0:v", "-map", "[a]", "-c:v", "copy",
                             "-c:a", "aac", "-b:a", "160k", "-ar", "48000", "-shortest", "-movflags", "+faststart", target],
                   "Putting the video together")
        made = probe(job.folder / target)
        outputs.append({"name": target.split("/")[1], "seconds": round(made["duration"], 1), "title": part["title"],
                        "bytes": (job.folder / target).stat().st_size})
        job.set(outputs=list(outputs))
    shutil.rmtree(job.folder / "work", ignore_errors=True)
    job.set(state="done", message="The video is ready", progress=100, outputs=outputs, notes=notes)


# ------------------------------------------------------------------ one worker, one job at a time

class Desk:
    def __init__(self):
        JOBS.mkdir(parents=True, exist_ok=True)
        self.jobs = {}
        for folder in JOBS.iterdir():
            if (folder / "job.json").exists():
                job = self.jobs[folder.name] = Job(folder)
                if job.data.get("state") in ("waiting", "downloading", "preparing", "rendering"):
                    job.set(state="error", message="The PC program was closed during this work.")
        self.work = queue.Queue()
        threading.Thread(target=self.serve, daemon=True).start()

    def new(self, **data):
        folder = JOBS / f"{time.strftime('%Y%m%d-%H%M%S')}-{secrets.token_hex(3)}"
        folder.mkdir(parents=True)
        job = Job(folder)
        job.set(created=int(time.time()), progress=0, message="", outputs=[], **data)
        self.jobs[job.id] = job
        return job

    def add(self, job, what, argument=None):
        job.stopped = False
        job.set(state="waiting", message="Waiting for the PC to be free", progress=0)
        self.work.put((job, what, argument))

    def serve(self):
        while True:
            job, what, argument = self.work.get()
            if job.stopped or not job.folder.exists():
                continue
            try:
                if what == "fetch":
                    job.set(state="downloading", message="Downloading the video")
                    download(job, argument)
                if what in ("fetch", "prepare"):
                    job.set(state="preparing", message="Looking at the video")
                    prepare(job)
                if what == "render":
                    render(job, argument)
            except Fail as e:
                job.set(state="stopped" if job.stopped else "error", message=str(e))
            except Exception as e:  # Anything else must not end the worker.
                job.set(state="error", message=f"Something went wrong on the PC: {type(e).__name__}: {e}"[:400])


# ------------------------------------------------------------------ the door

class Door:
    """Pairing: the code on the screen of the PC, typed once in the app."""

    def __init__(self):
        self.lock = threading.Lock()
        self.wrong = 0
        self.closed_until = 0
        self.new_code()

    def new_code(self):
        self.code = f"{secrets.randbelow(10 ** 6):06d}"

    def pair(self, code):
        with self.lock:
            if time.time() < self.closed_until:
                raise Fail("Too many wrong codes. Wait a minute.")
            if not hmac.compare_digest(str(code).encode(), self.code.encode()):
                self.wrong += 1
                if self.wrong >= 5:
                    self.wrong, self.closed_until = 0, time.time() + 60
                    self.new_code()
                    show_start()
                raise Fail("The code is not right.")
            token = secrets.token_urlsafe(32)
            settings = config()
            settings["tokens"] = (settings.get("tokens", []) + [digest(token)])[-10:]
            write_json(HOME / "config.json", settings)
            self.wrong = 0
            self.new_code()
            # The window has to show the code that counts now, for the next phone or a second pairing.
            show_start()
            return token

    def knows(self, header):
        token = header[7:] if header.startswith("Bearer ") else ""
        return bool(token) and digest(token) in config().get("tokens", [])


def digest(token):
    return hashlib.sha256(token.encode()).hexdigest()


desk = None
door = None


class Handler(BaseHTTPRequestHandler):
    server_version = "LimeAI-PC"
    protocol_version = "HTTP/1.1"
    timeout = 300

    def log_message(self, *args):
        pass

    def answer(self, value, status=200):
        body = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        if status >= 400:
            # What was not read of a refused request must not be taken for the next one.
            self.send_header("Connection", "close")
            self.close_connection = True
        self.end_headers()
        self.wfile.write(body)

    def body(self, limit=2_000_000):
        length = int(self.headers.get("Content-Length") or 0)
        if not 0 <= length <= limit:
            raise Fail("The message is too large.")
        value = json.loads(self.rfile.read(length) or b"{}")
        if not isinstance(value, dict):
            raise Fail("The message is not understood.")
        return value

    def upload(self, target, limit):
        length = int(self.headers.get("Content-Length") or -1)
        if not 0 < length <= limit:
            raise Fail("The file is empty or too large.")
        if length > shutil.disk_usage(target.parent).free - 500_000_000:
            raise Fail("There is not enough free space on the PC.")
        part = target.with_name(target.name + ".upload")
        try:
            with open(part, "wb") as out:
                left = length
                while left:
                    data = self.rfile.read(min(left, 1 << 20))
                    if not data:
                        raise Fail("The file did not arrive whole.")
                    out.write(data)
                    left -= len(data)
            os.replace(part, target)
        finally:
            part.unlink(missing_ok=True)

    def send_path(self, path):
        size = path.stat().st_size
        start = 0
        wanted = re.match(r"bytes=(\d+)-$", self.headers.get("Range", ""))
        if wanted and int(wanted.group(1)) < size:
            start = int(wanted.group(1))
        self.send_response(206 if start else 200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(size - start))
        if start:
            self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        self.end_headers()
        with open(path, "rb") as f:
            f.seek(start)
            shutil.copyfileobj(f, self.wfile, 1 << 20)

    def handle_one(self, method):
        try:
            self.route(method, [p for p in self.path.split("?")[0].split("/") if p])
        except Fail as e:
            self.answer({"error": str(e)}, 400)
        except (ValueError, KeyError, TypeError):
            self.answer({"error": "The message is not understood."}, 400)
        except (ConnectionError, TimeoutError, ssl.SSLError):
            self.close_connection = True

    def do_GET(self):
        self.handle_one("GET")

    def do_POST(self):
        self.handle_one("POST")

    def do_PUT(self):
        self.handle_one("PUT")

    def do_DELETE(self):
        self.handle_one("DELETE")

    def route(self, method, path):
        if method == "POST" and path == ["pair"]:
            token = door.pair(self.body().get("code", ""))
            return self.answer({"token": token, "name": socket.gethostname(), "version": VERSION})
        if not door.knows(self.headers.get("Authorization", "")):
            return self.answer({"error": "This phone is not paired with the PC."}, 401)
        if method == "GET" and path == ["status"]:
            return self.answer({
                "name": socket.gethostname(), "version": VERSION, "addresses": [f"{a}:{PORT}" for a in addresses()], "voice": bool(config().get("gemini_key")),
                "ready": all(tool(n) for n in ("ffmpeg", "ffprobe")),
                "free": shutil.disk_usage(HOME).free,
                "inbox": sorted(p.name for p in INBOX.iterdir() if p.suffix.lower() in VIDEO_TYPES)[:50] if INBOX.is_dir() else [],
            })
        if method == "POST" and path == ["update"]:
            if any(j.data.get("state") in ("waiting", "downloading", "preparing", "rendering") for j in list(desk.jobs.values())):
                raise Fail("The PC is busy. It updates later.")
            if not update():
                return self.answer({"updated": False, "version": VERSION})
            self.answer({"updated": True, "version": VERSION})
            self.server.again = True
            threading.Thread(target=self.server.shutdown, daemon=True).start()
            return None
        if method == "POST" and path == ["settings"]:
            wanted = self.body()
            settings = config()
            for name in ("gemini_key", "voice_name", "voice_model", "voice_speed"):
                if name in wanted:
                    settings[name] = str(wanted[name]).strip()[:200]
            write_json(HOME / "config.json", settings)
            return self.answer({"ok": True})
        if method == "GET" and path == ["jobs"]:
            # For a phone that lost its notes: which videos are here, and what was made of each.
            found = []
            for job in list(desk.jobs.values()):
                if job.data.get("chunks"):
                    made = job.data.get("outputs", []) + read_json(job.folder / "plan.json", {}).get("parts", [])
                    found.append({"id": job.id, "created": job.data.get("created", 0), "duration": job.data.get("duration", 0),
                                  "titles": [part.get("title", "") for part in made],
                                  "sizes": [file.stat().st_size for file in job.folder.glob("out/*.mp4")]})
            return self.answer({"jobs": found})
        if method == "POST" and path == ["jobs"]:
            return self.start_job(self.body())
        if len(path) >= 2 and path[0] == "jobs":
            job = desk.jobs.get(path[1])
            if not job:
                return self.answer({"error": "The PC does not have this work any more."}, 404)
            return self.job_route(method, job, path[2:])
        return self.answer({"error": "Not found."}, 404)

    def start_job(self, wanted):
        if wanted.get("url"):
            url = str(wanted["url"]).strip()
            if not re.match(r"https?://[^\s]+$", url) or len(url) > 2000:
                raise Fail("This is not a link.")
            job = desk.new(title=url[:200])
            desk.add(job, "fetch", url)
        elif wanted.get("inbox"):
            name = str(wanted["inbox"])
            file = INBOX / name
            if Path(name).name != name or file.suffix.lower() not in VIDEO_TYPES or not file.is_file():
                raise Fail("This file is not in the inbox folder of the PC.")
            job = desk.new(title=file.stem[:200])
            shutil.copyfile(file, job.folder / ("source" + file.suffix.lower()))
            desk.add(job, "prepare")
        elif wanted.get("upload"):
            suffix = Path(str(wanted["upload"])).suffix.lower()
            if suffix not in VIDEO_TYPES:
                raise Fail("This kind of file cannot be edited.")
            job = desk.new(title=Path(str(wanted["upload"])).stem[:200], suffix=suffix)
            job.set(state="upload", message="Waiting for the video")
        else:
            raise Fail('Send "url", "upload" or "inbox".')
        return self.answer(job.view())

    def job_route(self, method, job, rest):
        if method == "GET" and not rest:
            return self.answer(job.view())
        if method == "PUT" and rest == ["source"]:
            suffix = job.data.get("suffix")
            if not suffix or job.data.get("state") != "upload":
                raise Fail("This work does not wait for a video.")
            self.upload(job.folder / ("source" + suffix), 8_000_000_000)
            desk.add(job, "prepare")
            return self.answer(job.view())
        if method == "GET" and len(rest) == 2 and rest[0] in ("look", "out") and NAME.match(rest[1]):
            file = job.folder / rest[0] / rest[1]
            if file.is_file():
                return self.send_path(file)
        if method == "PUT" and len(rest) == 2 and rest[0] == "voice" and NAME.match(rest[1]):
            if Path(rest[1]).suffix.lower() not in AUDIO_TYPES or not re.match(r"p\d+(_l\d+)?\.", rest[1]):
                raise Fail("A voice file is named like p1.mp3 or p1_l2.wav.")
            (job.folder / "voice").mkdir(exist_ok=True)
            for old in (job.folder / "voice").glob(Path(rest[1]).stem + ".*"):
                old.unlink()
            self.upload(job.folder / "voice" / rest[1], 200_000_000)
            return self.answer({"ok": True})
        if method == "POST" and rest == ["render"]:
            if job.data.get("state") in ("waiting", "downloading", "preparing", "rendering", "upload"):
                raise Fail("The PC is still working on this.")
            info = probe(job.source())
            plan = checked_plan(self.body().get("plan"), info["duration"])
            job.set(outputs=[], notes=[])
            desk.add(job, "render", plan)
            return self.answer(job.view())
        if method == "POST" and rest == ["stop"]:
            job.stop()
            job.set(state="stopped", message="Stopped.")
            return self.answer(job.view())
        if method == "DELETE" and not rest:
            job.stop()
            desk.jobs.pop(job.id, None)
            shutil.rmtree(job.folder, ignore_errors=True)
            return self.answer({"ok": True})
        return self.answer({"error": "Not found."}, 404)


# ------------------------------------------------------------------ newer versions

# Start.bat is left alone, because Windows is reading it while this program runs.
UPDATED_FILES = ("lime_pc.py", "setup.ps1", "README.md", "GUIDE-bn.md")


def update(here=HERE, source=RELEASE):
    """Takes the newer program from the releases of LimeAI, when there is one. True when it did."""
    if os.environ.get("LIME_PC_NO_UPDATE") or (here / ".git").exists() or (here.parent / ".git").exists():
        return False
    try:
        with urllib.request.urlopen(source, timeout=30) as answer:
            packed = zipfile.ZipFile(io.BytesIO(answer.read(5_000_000)))
        program = packed.read("lime_pc.py")
        newer = int(re.search(rb"^VERSION = (\d+)", program, re.M).group(1))
        if newer <= VERSION:
            return False
        compile(program, "lime_pc.py", "exec")
        for name in UPDATED_FILES:
            if name in packed.namelist():
                part = here / (name + ".part")
                part.write_bytes(packed.read(name))
                os.replace(part, here / name)
        print(f"LimeAI PC is now version {newer}.", flush=True)
        return True
    except Exception as e:  # No internet must not keep the program from starting.
        print(f"No update this time ({type(e).__name__}).", flush=True)
        return False


# ------------------------------------------------------------------ start

def certificate():
    """A certificate of its own. The app remembers it when it pairs and accepts no other one."""
    cert, key = HOME / "cert.pem", HOME / "key.pem"
    if cert.exists() and key.exists():
        return cert, key
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID

    secret = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "LimeAI PC")])
    now = datetime.datetime.now(datetime.timezone.utc)
    made = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(secret.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - datetime.timedelta(days=1))
            .not_valid_after(now + datetime.timedelta(days=3650)).sign(secret, hashes.SHA256()))
    HOME.mkdir(parents=True, exist_ok=True)
    key.write_bytes(secret.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    os.chmod(key, 0o600)
    cert.write_bytes(made.public_bytes(serialization.Encoding.PEM))
    return cert, key


def addresses():
    found = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))  # Nothing is sent. This only picks the network card.
            found.append(s.getsockname()[0])
    except OSError:
        pass
    try:
        found += [a[4][0] for a in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)]
    except OSError:
        pass
    return [a for a in dict.fromkeys(found) if not a.startswith("127.")]


def show_start():
    home = [a for a in addresses() if not a.startswith("100.")]
    away = [a for a in addresses() if a.startswith("100.")]
    print("\n" + "=" * 56)
    print("  LimeAI PC is running. Keep this window open.")
    print("  In the app: Settings, then My PC")
    print(f"  Address : {', '.join(home) or 'not found'}")
    if away:
        print(f"  Away    : {', '.join(away)}   (Tailscale)")
    print(f"  Code    : {door.code}")
    print("=" * 56, flush=True)


def keep_awake():
    """Windows must not fall asleep while this program runs."""
    if WINDOWS:
        ctypes.windll.kernel32.SetThreadExecutionState(0x80000000 | 0x00000001)


def serve():
    global desk, door
    HOME.mkdir(parents=True, exist_ok=True)
    MUSIC.mkdir(exist_ok=True)
    INBOX.mkdir(exist_ok=True)
    missing = [n for n in ("ffmpeg", "ffprobe") if not tool(n)]
    if missing:
        sys.exit(f"{' and '.join(missing)} is missing. Run Setup.bat once.")
    cert, key = certificate()
    desk, door = Desk(), Door()
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)

    class Server(ThreadingHTTPServer):
        daemon_threads = True
        allow_reuse_address = not WINDOWS

        def get_request(self):
            sock, address = super().get_request()
            sock.settimeout(300)
            # The handshake happens in the thread of the request, so that one slow phone holds up no one.
            return context.wrap_socket(sock, server_side=True, do_handshake_on_connect=False), address

        def handle_error(self, request, client_address):
            pass

    try:
        server = Server(("0.0.0.0", PORT), Handler)
    except OSError:
        sys.exit("LimeAI PC is already running, or another program uses its port.")
    show_start()
    keep_awake()
    server.again = False
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    server.server_close()
    return server.again


def main():
    """Updates, then serves. The new program runs as a child, in the same window."""
    updated = update()
    if not updated:
        updated = serve()
    if updated:
        sys.exit(subprocess.call([sys.executable, str(HERE / "lime_pc.py")]))


if __name__ == "__main__":
    main()
