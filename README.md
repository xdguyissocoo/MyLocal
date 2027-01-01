# MyLocal

A native Android app for running and training your **own** local AI model entirely on-device — with a Linux terminal, attachments, chat history, **MCP server connections by URL**, and a built-in **Create Studio** for files, photos, and videos.

**Download:** Grab `MyLocal.apk` from the [Releases](https://github.com/xdguyissocoo/MyLocal/releases) page.

## Features

### Your own local AI (`LocalModelEngine`)
- Built from scratch in Java — **no open-source LLMs**, no cloud, no internet calls.
- Starts with minimal English words/grammar only. Unknown questions return *"I don't know that yet…"* until trained.
- Learns on-device from:
  - **Prompt → Response examples** (Train tab, `/train question => answer`, or long-press any message → *Teach correct answer*)
  - **Knowledge facts** (add/remove facts anytime so it remembers or unlearns them)
  - **Free text & imported `.txt` files** (learns vocabulary, coherent passage retrieval, and n-gram word transitions — multi-line code blocks and paragraphs keep their line breaks)
- **Specificity-aware recall (v1.3.1)** — IDF-weighted content matching with light stemming and two-way coverage gates: teaching *"make me a number guessing using python"* no longer hijacks unrelated Python requests like *"make me a calculator in python"*. Re-teaching the same prompt returns your newest answer, and asking for a different program you haven't taught yet tells you honestly instead of reusing a wrong script.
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

### MCP — Connect external tools & servers by URL
MyLocal speaks the real **Model Context Protocol (MCP)** (`com.mylocal.mcp`) — the AI model itself still runs 100% on-device with no cloud LLM, while MCP lets you connect optional external tool servers by URL.
- **Both MCP HTTP transports supported:**
  - **Streamable HTTP** (2025-03-26 spec, `…/mcp` URLs): `POST` JSON or SSE-framed replies, `Mcp-Session-Id` handling, `MCP-Protocol-Version` header, session re-establishment on expiry, HTTP 301/302/307/308 redirect following.
  - **Legacy HTTP + SSE** (2024-11-05 spec, `…/sse` URLs): long-lived SSE `GET` stream + `endpoint` event + message `POST`s.
  - **Auto** transport mode picks the right one automatically (or force HTTP / SSE in the UI).
- **Add a server by URL** three ways:
  - Tap **MCP** in the top bar → paste URL (**Paste** button supported) → **Save & Connect**.
  - In chat: `/mcp add https://your-server/mcp` (or local `http://192.168.x.x:8000/mcp`).
  - In Terminal: `mcp add http://192.168.x.x:8000/sse`.
- **Test Connection** button verifies a URL without saving it first, reporting server name/version, transport, protocol version, and capability counts.
- **Authentication & headers**: optional Bearer token and custom `Key: Value` headers per server; `INTERNET` and `usesCleartextTraffic` enabled for local LAN servers over `http://`.
- **Full MCP capabilities UI**:
  - **Tools**: browse all tools with descriptions and parameter types; run any tool with a dynamic form generated from its JSON `inputSchema` (strings, numbers, booleans, enums, arrays, objects + defaults) **or** switch to raw JSON.
  - **Resources**: browse `resources/list` and read contents via `resources/read`.
  - **Prompts**: browse `prompts/list` and fetch `prompts/get` with argument fields.
- **Rich results**: text, `structuredContent`, embedded resources, and base64 **images** (images are saved to disk and displayed/attached in chat).
- **Use MCP in chat**:
  - `@toolname args` (e.g. `@get_weather London` or `@search {"query":"MCP"}`) or `@server/tool args` runs a specific tool immediately.
  - Natural questions automatically run matching **read-only/safe** tools when "Automatically use matching MCP tools" is enabled (tools whose `destructiveHint` is set are never run from loose keyword matches).
  - Results stream into chat bubbles safely (persisted by message ID/timestamp, even if you switch chats or minimize the app mid-call).
- **Train your AI on MCP results**:
  - Tap **Train AI on Result** in any tool/resource result dialog, or enable **Learn from MCP tool results automatically**. Your model saves the knowledge to its permanent on-device memory (`LocalModelEngine`), recallable later even offline.

## In-chat slash commands
| Command | Description |
| --- | --- |
| `/mcp` | MCP status, connected servers, and help |
| `/mcp open` | Open the MCP server manager screen |
| `/mcp add <url> [name]` | Save and connect an MCP server by URL |
| `/mcp connect [name]` / `/mcp disconnect [name]` | Connect or disconnect enabled/matching servers |
| `/mcp tools [filter]` | List live tools from connected MCP servers |
| `/mcp call <tool> [args]` or `/tool <tool> [args]` | Call a tool with `key=value` pairs, plain text, or JSON |
| `/mcp resources` / `/mcp read <uri>` | List or read MCP resources |
| `/mcp prompts` | List MCP prompts |
| `@toolname [args]` | Run an MCP tool directly from chat |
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

### Terminal `mcp` commands
`mcp`, `mcp list`, `mcp add <url> [name]`, `mcp connect [name]`, `mcp disconnect [name]`, `mcp remove <name>`, `mcp tools`, `mcp resources`, `mcp read <uri>`, `mcp call <tool> [args]`, or shorthand `mcp <tool> [args]`.

### Try it quickly with a public MCP server
Type this in chat:
```
/mcp add https://mcp.deepwiki.com/mcp
```
Once it says connected, ask: `@read_wiki_structure {"repoName":"modelcontextprotocol/servers"}` (or open **MCP → Tools** and run tools with the form).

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
- `src/com/mylocal/mcp/` — `McpClient` (pure-Java Streamable HTTP + SSE protocol client), `McpManager` (connection pool, persistence, chat integration), `McpModels`, `McpServerConfig`, `McpArgBuilder` (schema-driven argument extraction & safe tool matching), `McpActivity` (MCP UI)
- `src/com/mylocal/ui/` — UI helpers and `DrawView` (painting canvas)
