# MyLocal

A native Android app for running and training your **own** local AI model entirely on-device — with a Linux terminal, attachments, chat history, **MCP server connections by URL**, a built-in **Create Studio**, **Claude-compatible plugin/skill installation**, and **GitHub, weather, Wikipedia, and custom REST connectors**.

**Download:** Grab `MyLocal.apk` from the [Releases](https://github.com/xdguyissocoo/MyLocal/releases) page.

## Features

### Your own local AI (`LocalModelEngine`)
- Built from scratch in Java — **no open-source LLMs**, no cloud, no internet calls.
- Starts with minimal English words/grammar only. Unknown questions return *"I haven't been taught that specific request yet"* until trained.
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

### Plugins, Skills & Connectors (v1.4.0)
MyLocal can install **Claude-compatible skills, commands, agents, and MCP servers** directly from GitHub repositories, ZIP/`.skill` archives, or pasted Markdown — plus manage **GitHub, weather, Wikipedia, and custom REST connectors**.

#### Plugins & Connectors screen (tap **Plugins** button in chat)
Three tabs:
- **Skills & Plugins** — browse, install, run, train, and manage installed skills/commands/agents
- **Connectors** — GitHub token, built-in Weather/Wikipedia, custom REST connectors, one-tap MCP presets, API tokens/secrets
- **Marketplace** — browse and install from Claude plugin marketplaces (Official, Superpowers, 42Crunch, WSHobson Agents, etc.)

#### Installing Claude skills & plugins
Multiple source formats supported:
- **GitHub owner/repo** — `anthropics/skills`, `anthropics/claude-plugins-official`, `obra/superpowers`, `wshobson/agents`
- **Scoped subfolder URLs** — `https://github.com/anthropics/skills/tree/main/skills/pdf` installs only the `pdf` skill
- **Raw SKILL.md URLs** — `https://raw.githubusercontent.com/anthropics/skills/main/skills/pdf/SKILL.md`
- **`github:` shorthand** — `github:owner/repo/path/to/SKILL.md`
- **Local `.zip` / `.skill`** — archive files from device storage (with Zip Slip & bomb protection, wrapper-dir unwrap)
- **Pasted Markdown** — paste a `SKILL.md`, command, or agent markdown directly in the UI

Installed item types:
- **Skills** (`.claude-plugin/` root, `skills/<name>/SKILL.md`) — can auto-apply in chat based on trigger keywords
- **Commands** (`commands/**/*.md`) — invoked via slash, e.g. `/review-pr 42`
- **Agents** (`agents/*.md`) — invoked via `/agent <name> <task>`
- **MCP servers** from `.mcp.json` or `.claude-plugin/plugin.json` `mcpServers` — connected in background, tools available to `@tool` in chat and auto-trigger

#### Skill features per installed item
- **Run in Chat** — executes the skill with arguments and streams result into chat
- **Train model on skill** — teaches your on-device model the skill's instructions & bundled references (so it recalls them later even offline)
- **Copy Full Prompt** — builds a complete prompt (expanded arguments, bundled files, honest footer) for pasting into any external LLM
- **Enabled / Auto-apply toggles** — user preferences preserved on reinstall/upgrade
- **Reinstall / Uninstall** — refresh from original source or remove completely
- **Bundled reference files** — `REFERENCE.md`, scripts, docs downloaded alongside skill and available offline

#### Connectors
- **GitHub** — set a Personal Access Token (saves to `GITHUB_TOKEN` / `GITHUB_PERSONAL_ACCESS_TOKEN` env) for authenticated API access (5000/hr vs 60/hr unauthenticated). Quick actions: `whoami`, `repos`, `repo`, `issues`, `create_issue`, `read`, `ls`, `prs`, `create_pr`, `commits`, `branches`, `search_repos`, `search_code`, `create_repo`.
  - In chat: `@github <request>` (e.g. `@github issues octocat/Hello-World`, `@github read main.py from microsoft/vscode`) or `/github <op> [args]`
  - Natural fallback: "list issues for owner/repo", "show file README.md in octocat/Hello-World" without `/github` prefix
- **Weather** (built-in, Open-Meteo API, zero key) — auto-enabled in chat for "weather in Tokyo", "what's the weather in London?"
- **Wikipedia** (built-in, zero key) — `@wiki Photosynthesis` or `/connector run wikipedia Photosynthesis`
- **Custom REST** — add your own connector: name, URL template with `{input}`, GET/POST/PUT/PATCH, headers, body template, trigger keywords, auto-enabled toggle
- **One-tap MCP presets** — DeepWiki (`https://mcp.deepwiki.com/mcp`), Context7 (`https://mcp.context7.com/mcp`), GitHub MCP (`https://api.githubcopilot.com/mcp/`), Hugging Face (`https://huggingface.co/mcp`) — saves and connects in one tap
- **Plugin API Tokens / Secrets** — store tokens once (e.g. `GITHUB_PERSONAL_ACCESS_TOKEN`, `ACME_API_KEY`) and they auto-substitute into MCP headers/auth on reinstall

#### Marketplace browsing
- Official Anthropic marketplace: `https://github.com/anthropics/claude-plugins-official` (316 plugins, SHA-pinned)
- Third-party: `obra/superpowers` (relative `./` paths resolved to repo root), `wshobson/agents`, `42Crunch-AI/claude-plugins`, `anthropics/claude-code`, `anthropics/skills` (curated collections via `skills` array)
- Filter by name/category, **Install All Visible** with batch summary (failures listed)
- Persistent catalog cache in `files/plugins/last_marketplace.json`

#### Slash commands for plugins & connectors
| Command | Description |
| --- | --- |
| `/plugins` or `/plugin open` | Open Plugins & Connectors UI |
| `/plugin install <github-url>` | Install skills/plugins from GitHub URL, ZIP, or pasted markdown |
| `/plugin list` | List installed skills, commands, agents |
| `/skills` | List installed skills (filter: `/skills <query>`) |
| `/skill <name> <args>` | Run a skill explicitly with args |
| `/agent <name> <task>` | Run an agent |
| `/<commandName> <args>` | Run an installed slash command (exact match only) |
| `/github <op> [args]` | GitHub connector (`whoami`, `repos`, `issues`, `read`, `ls`, `prs`, `search_repos`, etc.) |
| `/connector list` | List connectors (weather, wikipedia, custom) |
| `/connector run <name> <input>` | Run a custom connector |

#### Natural chat integration
- `@github <request>` — routes to real GitHub API on background thread
- **Auto-trigger skills** — when a skill's `autoTrigger` is on and its trigger keywords match the message (score > 0.66), the skill runs safely (shell commands skipped) and streams result. Global toggle in **Plugins → Skills & Plugins → Auto-apply skills in chat**.

### In-chat slash commands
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

### Terminal `mcp` and `github` commands
`mcp`, `mcp list`, `mcp add <url> [name]`, `mcp connect [name]`, `mcp disconnect [name]`, `mcp remove <name>`, `mcp tools`, `mcp resources`, `mcp read <uri>`, `mcp call <tool> [args]`, or shorthand `mcp <tool> [args]`.

`plugins`, `plugin list`, `plugin install <url>`, `plugin open`, `skills`, `skill <name> [args]`, `agent <name> [task]`, `github <op> [args]`, `connector list`, `connector run <name> <input>`.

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
- `src/com/mylocal/plugins/` — `SkillStore`, `SkillItem`, `SkillRunner`, `ClaudePackageInstaller`, `GitHubClient`, `ConnectorStore`, `ConnectorRunner`, `PluginCommands`, `PluginsActivity`, `YamlFrontmatter`, `Base64Codec`, `McpBridge`, `McpManagerBridge`, `CustomConnector`
- `src/com/mylocal/ui/` — UI helpers and `DrawView` (painting canvas)

## Honest limits
- **Your on-device model is not Claude**. Skills execute real shell commands, MCP tool calls, GitHub/weather/Wikipedia REST API calls, and trained recall — they do **not** run cloud LLM reasoning over prose instructions. For Claude-style reasoning on the same instructions, tap **Copy Full Prompt** in Plugins and paste into your preferred AI.
- **stdio MCP servers** (`"command": "npx", "args": ["@modelcontext/..."]`) are **not** run natively on Android — they are listed honestly as "skipped stdio" during install with the server name, so you know they weren't connected.
- **GitHub unauthenticated limit is 60 requests/hour** per IP — save a Personal Access Token in **Plugins → Connectors** to get 5000/hr and avoid errors on batch installs or heavy connector use.
- **Model recall is exact, not generative** — it retrieves verbatim learned text (Q&A, facts, skill passages). Unknown questions return *"I haven't been taught that specific request yet"* rather than hallucinating.
- **In-place updates preserve memory** — install over v1.3.1 without uninstalling or clearing storage. **Do not uninstall or clear app data** if you want to keep your models, memories, and installed plugins.
- **Same signing key** — APKs are signed with the same certificate (sha256 `de993c122d2e561acdf650b68c1531cd45a6b8ed412087751002aacf373ff93f`) so in-place upgrades work on Android 24+.
