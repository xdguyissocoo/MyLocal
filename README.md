# MyLocal

A native Android app for running and training your **own** local AI model entirely on-device — with a Linux terminal, attachments, chat history, and a built-in **Create Studio** for files, photos, and videos.

**Download:** Grab `MyLocal.apk` from the [Releases](https://github.com/xdguyissocoo/MyLocal/releases) page.

## Features

### Your own local AI (`LocalModelEngine`)
- Built from scratch in Java — **no open-source LLMs**, no cloud, no internet calls.
- Starts with minimal English words/grammar only. Unknown questions return *"I don't know that yet…"* until trained.
- Learns on-device from:
  - **Prompt → Response examples** (Train tab, `/train question => answer`, or long-press any message → *Teach correct answer*)
  - **Knowledge facts** (add/remove facts anytime so it remembers or unlearns them)
  - **Free text & imported `.txt` files** (learns vocabulary, sentence retrieval, and n-gram word transitions)
- Persists all learned state per model in internal storage (`files/models/<id>/state.json`).
- **Unlimited permanent memory** — remembers *everything* you teach (facts, Q&A examples, free text) with no caps or expiry, persisted across restarts.
- **True forgetting** — removing an item deletes it from facts, examples, corpus, **and rebuilds the model's n-gram weights** so nothing of it remains.
  - `/forget` opens a searchable checklist picker to select exactly what the model forgets.
  - `/forget <words>` forgets all learned items matching those words.
  - `/forget <number>` forgets fact `#number` (from `/knowledge`).
  - `/forget all` wipes learned memory (with confirmation).
  - Train tab also includes a **Memory** browser where you can search and forget individual items.
- **Name, create, switch, and delete models** — each model is its own separate brain.
- **Restrictions** — add/remove custom restrictions, one-tap presets, or "Remove All Restrictions". Manage in **AI Settings**, the quick bar, or `/restrict` commands.

### Linux Terminal
- Real interactive device shell (`/system/bin/sh`) with persistent session and quick command buttons (`ls`, `pwd`, `whoami`, etc.).
- Built-in `ai <question>` command lets you talk to your model directly from the terminal.
- Commands run inside Android's normal app sandbox (not root).

### Attachments & Camera
- Attach gallery photos, gallery videos, files, **take a photo with camera**, or **record video with camera**.
- Tap **+ → Create new file / photo / video…** to create media in-app and attach it straight to your chat.
- Attachments are stored locally and displayed in chat bubbles.

### Chat History
- Automatic per-model chat history with titles and timestamps.
- **History** screen lets you reopen, rename, or delete chats (filter by this model or all models).

### Create Studio (Create button or + → Create)
- **File creation** — create `.txt`, `.md`, `.py`, `.sh`, `.json`, `.java`, etc., edit, rename, export to device, delete, or **train your AI directly on the file**.
- **Photo creation**
  - Freehand drawing canvas: color palette, brush sizes, undo, clear, text stamps, save as PNG.
  - Text-prompt art generator: original procedural art on-device (Space, Sunset, Neon, Mandala, or Auto from your words) with optional caption.
  - Saved photos can be attached to chat, opened, exported, or deleted.
- **Video creation (`.mp4`)**
  - Encodes real **H.264 MP4** video files on-device using Android's `MediaCodec` + `MediaMuxer` (YUV420 frames).
  - Styles: Space, Sunset, Neon, Mandala, **Text Slides** (each line becomes an animated slide), or **My Drawing** (animates your drawing).
  - Choose duration (3s / 5s / 8s / 12s), preview videos in-app, attach to chat, or export to storage.

## In-chat slash commands
| Command | Description |
| --- | --- |
| `/train prompt => answer` | Teach a question/response pair |
| `/remember <fact>` | Add a fact to knowledge |
| `/knowledge` | List all knowledge facts |
| `/forget` | Open checklist to select what to forget |
| `/forget <words>` | Forget all items matching text |
| `/forget <n>` | Forget knowledge fact #n |
| `/forget all` | Erase all learned memory |
| `/memory` | Show memory summary |
| `/imagine <topic>` | Improvise creatively from learned words |
| `/restrict <rule>` | Add a restriction |
| `/restrictions` / `/unrestrict <n>` | List or remove restrictions |
| `/name <new name>` | Rename the current model |
| `/help` | Show commands |

## Build from source
Requirements: `aapt2`, `javac` (JDK 8+), `d8`, `apksigner`, `zip`, `keytool`, and Android SDK API 33 `android.jar`.

Place `android.jar` into `libs/android.jar` or set `ANDROID_HOME` to your Android SDK directory, then run:
```sh
./build.sh
```
The script compiles resources with `aapt2`, compiles Java with `javac`, dexes with `d8`, packages and signs `MyLocal.apk` using a generated keystore in `keystore/`.

## Project structure
- `src/com/mylocal/ai/` — chat UI, model engine, storage, training, terminal, settings, history, FileProvider
- `src/com/mylocal/create/` — `CreatorActivity` (Create Studio), `ArtGenerator` (procedural art), `Mp4Encoder` (MediaCodec MP4 encoder)
- `src/com/mylocal/ui/` — UI helpers and `DrawView` (painting canvas)
