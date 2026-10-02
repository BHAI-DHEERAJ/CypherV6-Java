# Cypher

A Minecraft **1.8.9** Forge client, forked from [KeystrokesMod](https://github.com/KeystrokesMod/KeystrokesMod) V5.

It started life as an on-screen WASD/mouse overlay and grew into a full utility client: an
animated click GUI, 80 modules, per-module keybinds, switchable profiles, a runtime script
engine, five languages, and a HUD you can move around.

This repository is the complete source tree. Build it with Gradle, drop the jar into
`.minecraft/mods`, and the client attaches through Forge's mixin system — no launcher
patching, no separate core mod.

---

## Contents

- [Requirements](#requirements)
- [Building](#building)
- [Installing](#installing)
- [First run](#first-run)
- [Commands](#commands)
- [Files it writes](#files-it-writes)
- [Keystroke overlay](#keystroke-overlay)
- [Scripts](#scripts)
- [Modules](#modules)
- [Project layout](#project-layout)
- [Dependencies](#dependencies)
- [Notes and gotchas](#notes-and-gotchas)
- [Credits and licence](#credits-and-licence)

---

## Requirements

| | |
|---|---|
| Minecraft | 1.8.9 |
| Forge | `11.15.1.2318-1.8.9` (any 1.8.9 Forge) |
| Mappings | `stable_20` (in `build.gradle`, not configurable per-build) |
| Java | **JDK 8** — mandatory, see below |
| Gradle | 4.7, via the bundled wrapper (do not install it yourself) |
| Build plugins | ForgeGradle `2.1-SNAPSHOT`, Mixingradle `0.6-SNAPSHOT`, Lombok `1.18.22` |

### Why JDK 8 specifically

Two independent reasons, both fatal:

1. `build.gradle` sets `sourceCompatibility`/`targetCompatibility` to `1.8`, and the mixin
   manifest declares `compatibilityLevel: JAVA_8`.
2. ForgeGradle 2.1 and Gradle 4.7 predate the module system. On a modern JDK the build dies
   during plugin resolution, before it ever reaches your code:

   ```
   * What went wrong:
   Could not create service of type ScriptPluginFactory using BuildScopeServices.createScriptPluginFactory()
   ```

   That error has nothing to do with your code — it means "wrong Java". Point `JAVA_HOME`
   at a JDK 8 install and it goes away.

At runtime you also need a **JDK, not a JRE**, if you use the script engine: it calls
`ToolProvider.getSystemJavaCompiler()` to compile scripts on load.

---

## Building

### 1. Point at a JDK 8

In PowerShell, for the current session only:

```powershell
$env:JAVA_HOME="$env:USERPROFILE\Downloads\jdk8u504-b01"
$env:Path="$env:JAVA_HOME\bin;$env:Path"
java -version      # must print 1.8
```

On macOS/Linux, export `JAVA_HOME` to a JDK 8 directory instead. To make it permanent on
Windows, set `JAVA_HOME` as a user environment variable.

### 2. Build

```powershell
.\gradlew.bat compileJava --offline     # fast type-check, no jar
.\gradlew.bat build --offline           # full build -> build\libs\cypher-v2.jar
.\gradlew.bat runClient                 # launch a dev instance with the client loaded
```

Equivalent on Linux/macOS: `./gradlew compileJava --offline`.

Useful variations:

| Command | What it does |
|---|---|
| `.\gradlew.bat build` | Full build, skips the cache-only fast path (use after changing a dependency) |
| `.\gradlew.bat clean build` | Wipes `build/` first — use when a mixin refmap looks stale |
| `.\gradlew.bat jar` | Jar only, skips the reobf/sources chain if you only want the artifact |
| `.\gradlew.bat copyDep` | Dumps the runtime classpath into `dependencies/` for manual inspection |
| `.\gradlew.bat --stop` | Kills the Gradle daemon (see troubleshooting) |

`--offline` works once ForgeGradle and the mixin dependencies are in `~/.gradle`. The
first build always needs network access.

### 3. What you get

`build/libs/cypher-v2.jar` — a single self-contained jar. The three bundled libraries from
`libraries/` are exploded into it via the `embed` configuration, so there is nothing else
to install.

### Troubleshooting

**Build fails with `Could not create service of type ScriptPluginFactory`**
Wrong Java. `java -version` should say 1.8.

**`libraries/*.jar` is "in use" and cannot be deleted or replaced**
A Gradle daemon is holding the jar open. Run `.\gradlew.bat --stop`, or kill the leftover
`java.exe` from Task Manager. This bites most often on Windows, where a locked file cannot
be overwritten by the next build either.

**Mixin injection fails at runtime, or a module is silently inert**
The refmap went stale. `mixins.cypher.json` points at `mixins.cypher.refmap.json`, generated
at build time. If you moved an injection to a different method, run
`.\gradlew.bat clean build` so it is regenerated.

**First build hangs or fails downloading ForgeGradle snapshots**
ForgeGradle 2.1 pulls `2.1-SNAPSHOT` artifacts that occasionally rotate out of the Forge
maven. Retry; if it persists, clear `~/.gradle/caches/modules-2` and rebuild online.

---

## Installing

Copy `build/libs/cypher-v2.jar` into your `.minecraft/mods` folder next to Forge
`1.8.9-11.15.1.2318`. That is the whole install.

- Back up any existing client jar — they replace each other, so only one can be loaded.
- The jar declares `modid = "fullbright"` in `Client.java`, which is what Forge uses for its
  own bookkeeping. Cosmetic only.
- The client is client-side. It sends nothing to any third party except where a module
  explicitly does (Hypixel API lookups, OpenAI, Discord — see [Notes](#notes-and-gotchas)).

---

## First run

Launch Minecraft with the jar installed and you will see the keystroke overlay in the
bottom-left corner.

Press **`6`** to open the click GUI (that is the `Gui` module's default bind, stored as
LWJGL keycode 54). It disables itself immediately after opening — you toggle it, not hold it.

### In the click GUI

| Action | Result |
|---|---|
| Left-click a module | Toggle it on/off |
| Left-click a setting | Cycle a button, advance a mode, drag a slider |
| Left-click a module's bind | Enter binding mode, then press a key |
| `0` or `ESC` while binding | Clear the bind |
| Right-click a module | Hide/unhide its HUD entry |
| Mouse button 3+ while binding | Bind a mouse button |
| `ESC` | Close the GUI |

Binds are stored per profile, so switching profiles switches your whole key layout.

### Enabled by default

`Command chat`, `AntiBot`, `ClientTheme`, `Optimize` — these are the four the client turns
on for you at startup.

### GUI module settings

Theme, font (Minecraft / Product Sans / Tenacity), rainbow outlines, translucent background,
auto-arrange, tooltips, watermark removal, preview player model, and a reset-position button.

---

## Commands

Commands are typed in chat behind an **identifier** — `.`, `#` or `@` by default,
switchable in the `Command chat` module's settings. Everything below assumes `.`.

Run `.help` in game for the built-in list.

### Modules and binds

| Command | Effect |
|---|---|
| `.bind <module> <key>` | Bind a key by module name, e.g. `.bind Fly R` |
| `.binds` | List every module that currently has a bind |
| `.hide <module>` / `.show <module>` | Hide or restore a module's HUD entry |
| `.rename <module> <name> [info]` | Override a module's display name and info string |
| `.panic` | Disable every enabled module at once |

### Profiles

| Command | Effect |
|---|---|
| `.profiles` (`.p`) | List saved profiles |
| `.profiles save <name>` | Save current state (2–10 alphanumeric chars) |
| `.profiles load <name>` | Load a profile |
| `.profiles remove <name>` | Delete a profile |

### Shareable settings

| Command | Effect |
|---|---|
| `.export <module>` | Copy that module's settings to the clipboard as JSON |
| `.import <module>` | Load settings for a module from clipboard JSON |

### Client

| Command | Effect |
|---|---|
| `.resetgui` | Reset the click GUI position |
| `.folder` | Open `.minecraft/keystrokes/` in your file manager |
| `.clientname <name>` | Override the watermark text |
| `.clientspoofer <brand>` | Set the spoofed client brand string |
| `.killmessage <text>` | Set the kill message text |
| `.fakechat <text>` | Set the fake chat message |
| `.clear` | Clear the client's on-screen command log |
| `.debug` | Toggle the debug info renderer |
| `.ping` | Show server ping |
| `.update` | Check for and download a newer client jar |

### Friends, enemies, proxies

| Command | Effect |
|---|---|
| `.friend <name\|clear>` (`.f`) | Toggle a friend (auto-friends are treated differently by several modules) |
| `.enemy <name\|clear>` (`.e`) | Toggle an enemy |
| `.proxy list` | List SOCKS5 proxies from `proxies.txt` |
| `.proxy add <host:port>` | Add one |
| `.proxy remove <host:port>` | Remove one |
| `.proxy clear` | Remove all |

### Integrations

| Command | Effect |
|---|---|
| `.setkey <hypixel api key>` | Validate and store a Hypixel API key in memory |
| `.duels <player>` | Fetch that player's Duels stats (W/L, WLR, winstreak, threat) |
| `.chat gpt <prompt>` | Send a prompt to ChatGPT |
| `.chat gpt setkey <apikey>` | Store the OpenAI key in memory |
| `.chat gpt help` | Show the ChatAI sub-commands |

### Vanilla command

`/keystrokesmod` opens the keystroke overlay's own configuration screen (position, colour,
mouse buttons on/off).

---

## Files it writes

Everything lives under one folder in your game directory:

```
.minecraft/keystrokes/
├── profiles/           one .json per profile, autosaved every 2 min and on world change
├── scripts/            your Java scripts (see Scripts)
├── customCapes/        capes for the CustomCape module
├── clickPatterns/      recordings for the RecordClick module
└── proxies.txt         SOCKS5 proxies for the IPTest module
```

A `default` profile is created on first launch. Deleting the `keystrokes` folder resets
every setting, bind and profile — it is safe to delete while the game is closed.

---

## Keystroke overlay

The original KeystrokesMod feature, still the thing that draws first: WASD keys and mouse
buttons with a configurable colour, position and border, plus optional mouse-button row.

It renders whenever the game has focus and F3 debug is off. Configure it with
`/keystrokesmod`, or leave it and use the GUI module's watermark/HUD settings.

---

## Scripts

`.minecraft/keystrokes/scripts/*.java` are compiled at load time and appear in the click GUI
under their own **Scripts** category, alongside **Profiles**. Each script becomes a bindable,
toggleable unit with `onEnable`/`onDisable` and access to the client's event bus and
reflection helpers.

This needs a **JDK** at runtime (`getSystemJavaCompiler()` returns null on a JRE). Scripts
compile into a temp directory (`%TEMP%/cmF2ZW5fc2NyaXB0cw`) and are cleaned up on launch;
that directory is not yours to edit.

---

## Modules

**80 modules across 11 categories.** Four are enabled on startup.

**client (7)** — Gui, Settings, Language, Notifications, Command chat, Command line, Optimize

**combat (7)** — KillAura, LBAura, RageBot, Reach, AutoClicker, HitBox, HitSelect

**legit (21)** — AuraLB, AutoMine, BedBreakerLB, BedDefenderLB, CoverWall, EspCorners,
Freelook, FreecamLB, GeneratorESP, GigaLB, ModuleNotification, Murder Mystery,
NametagsLB, RightSpamLB, SafewalkLB, ToggleSprint, TracersLB, TriggerBot, VelocityLB,
VelocityNew, WTap

**movement (8)** — Fly, InvMove, KeepSprint, LongJump, NoSlow, Speed, Sprint, TargetStrafe

**render (16)** — BedESP, ClientTheme, CustomCape, CustomFOV, CustomName, FreeLook, Freecam,
HUD, NoBackground, NoCameraClip, NoHurtCam, Particles, PlayerESP, Potions, TargetHUD,
Watermark

**world (5)** — AntiBot, BedAura, SafeWalk, Scaffold, Tower

**exploit (5)** — ClientSpoofer, Disabler, ExploitFixer, ModSpoofer, ViaVersionFix

**player (2)** — Blink, ChestStealer

**other (6)** — ChatAI, IPTest, KillMessage, RecordClick, RotationHandler, SlotHandler

**minigames (2)** — Bed Wars, Duels Stats

**fun (1)** — HitLog

### Registered but not listed

A few modules exist in source but are not in `ModuleManager`, so they never load:
`AirStuck`, `AntiVoid`, `AntiShuffle`, `Animations`, `FakeChat`. Add an `addModule(...)` line
to `ModuleManager.register()` to enable any of them — the GUI, binds and persistence pick it
up from there with no other changes.

### PvP and ESP notes

- **`VelocityLB`** reacts to `PostVelocityEvent` (or a rising `hurtTime`) and performs ordinary
  PvP inputs: jump reset, sprint reset, sneak. Sneaking takes you out of sprint so your *next*
  hit deals base knock-back instead of the sprint bonus — it does nothing to knock-back you
  receive. Modes: `Jump reset`, `Sprint jump`, `Sneak`, `Jump + sneak`, `Combined`.
- **`VelocityNew`** reads the motion the server just applied and drives input against it —
  face back into the shove (yaw clamped by `Max turn`), counter-strafe, an `A`/`D` shuffle, a `W`
  tap or a sneak. No packet is cancelled or scaled anywhere in it.
- **`WTap`** drops `W` for a few milliseconds after a hit and re-presses it, which re-sends the
  sprint state and lines the next attack up with the knock-back bonus, then optionally flicks
  sideways. Modes: `W tap`, `W + strafe`, `S tap`, `Combo`.
- **`EspCorners`** and **`GeneratorESP`** draw in world space during `Render3DEvent` with the
  depth test off — the same approach `MurderMystery` and `BedESP` use — so no matrix projection
  is involved. `EspCorners` strokes only the four box corners; `GeneratorESP` walks a cylinder
  around you on a `Rate` timer and caches the hits.
- **`Freelook`** is a port of [cxntered/Freelook](https://github.com/cxntered/Freelook). It
  shares the existing `orientCamera` injection with `FreeLook` rather than adding a second hook,
  so only one of the two drives the camera. `Snaplook` is the part that matters on strict servers:
  it pushes the camera angles onto the body so the server-tracked head matches what is rendered.
- **`ESP`** picks a draw style and a colour rule independently. Styles are sub-modes: `Box`
  (wireframe with a fill), `2D` (screen-space rectangle built from the eight projected bounding-box
  corners), `Legacy 2D` (the old two-rail silhouette) and `Glow` (model re-rendered tinted).
  Colours are `Distance`, `Health`, `Static` and `Rainbow`, with hurt/invisible/friend overrides
  checked before the colour mode so they win over it.
- **`LBAura`** is the LiquidBounce-style aura, kept separate from `KillAura` so you can compare
  them. It picks a target by distance, health, hurt time or yaw, then walks toward the aim point
  using `AimSimulator.rotMove` with the **GCD** correction — servers reconstruct the angle the mouse
  could physically have produced, so a rotation that is not a multiple of the sensitivity-derived
  granularity is the most obvious tell. `Jitter` keeps the aim point off dead centre. Hits go out
  through `Utils.attackEntity` like a manual click; no packet is cancelled or the hit result edited.

### Adding a module

1. Extend `Module` in `keystrokesmod/module/impl/<category>/`, pass `super(name, category)`,
   and `registerSetting(...)` whatever it needs.
2. Implement `onUpdate()`, `onRender2DEvent()` or event-bus handlers.
3. Register the event bus in your constructor if you use `@EventListener`.
4. Add one `this.addModule(new YourModule());` line in `ModuleManager.register()`.

The click GUI, keybind handling and profile persistence are all derived from that one line.

---

## Project layout

```
src/main/java/keystrokesmod/
├── Client.java                 @Mod entry point: FML init, tick + render dispatch
├── Const.java                  name, version, changelog, update URL
├── anticrack/                  AntiCrack stub
├── clickgui/                   ClickGui screen + components (module, bind, slider, mode, button)
├── dynamic/                    Dynamic interface (init/exit lifecycle)
├── event/                      client / render / player / world / network event types
├── eventbus/                   EventBus, EventDispatcher, @EventListener, subscription filtering
├── keystroke/                  WASD + mouse overlay, its config screen, /keystrokesmod command
├── mixins/
│   ├── MixinLoader.java        IFMLLoadingPlugin — mixin bootstrap
│   └── impl/                   50 mixins + accessors (client, entity, gui, network, render, world)
├── module/
│   ├── Module.java             base class: name, category, settings, bind, state
│   ├── ModuleManager.java      registration list — the source of truth for what ships
│   ├── setting/                Setting + Button/Mode/Slider/SubMode implementations
│   └── impl/                   client, combat, legit, movement, render, world, player,
│                               exploit, fun, other, minigames
├── performance/                FastLightUpdater (block light updates off the main thread)
├── script/                     runtime Java script engine (compile, load, invoke)
└── utility/                    Utils, Reflection, MoveUtil, render helpers, fonts,
                                profiles, i18n, clicks, aim, packet, socks

src/main/resources/
├── mcmod.info                  Forge mod metadata
├── mixins.cypher.json          mixin manifest + refmap name (52 entries)
└── assets/keystrokesmod/
    ├── fonts/                  Minecraft, Product Sans, Tenacity, icon
    ├── i18n/                   5 language JSON files
    ├── images/                 block icons used by ESP modules
    ├── shaders/                rrect, rrectGradient, rrectOutline, gaussian (GLSL)
    ├── sounds/                 toggle and click sounds
    ├── stafflists/             Hypixel staff name lists
    └── textures/               capes, watermarks, GUI backgrounds

libraries/                      jars embedded into the final artifact
.github/workflows/gradle.yml    CI: JDK 8, ./gradlew build, artifact upload
```

---

## Dependencies

Three jars live in `libraries/` and are exploded into the final jar by the `embed`
configuration:

| Jar | Why |
|---|---|
| `fastutil-core-8.5.14.jar` | primitive collections, used throughout entity/list handling |
| `json-20220924.jar` | config, profile and i18n serialisation |
| `discord-rpc.jar` | bundled, but currently unreferenced by any source file |

Plus `commons-io`, `lombok` and `org.jetbrains:annotations` from Gradle, and Forge/LWJGL on
the Forge side.

---

## Notes and gotchas

**`Utils.nullCheck()` returns `true` when the player and world are *valid*.** It reads
inverted at a glance and it has been the cause of several modules silently doing nothing.
If a module seems inert, check that guard first.

**API keys live in memory only.** `.chat gpt setkey` and `.setkey` hold their keys in static
fields for the session; nothing is written to disk or to this repo. Don't paste a key into
source.

**The auto-updater is currently inert.** `AutoUpdate` parses a GitHub releases JSON from
`Const.VERSION_URL`, which is an empty string, so both the startup check and `.update` fail
harmlessly with "Fail to check latest version." Set that constant to a real releases URL to
switch it on.

**`mcmod.info` still describes upstream.** It lists `modid: keystrokes` and the KeystrokesMod
name/credits, while `Client.java` declares `modid: fullbright`. Forge reads `Client.java`;
`mcmod.info` is legacy metadata.

**The mixin manifest is the contract.** `mixins.cypher.json` lists 52 mixins and accessors
and points at a build-time-generated refmap. Adding a mixin means adding it in three places:
the class, the manifest, and (if it targets obfuscated names) a refmap rebuild.

**Most modules are Hypixel-aware.** A large share of the speed, long-jump, scaffold and
disabler code branches on `Utils.isHypixel()`. Off Hypixel those modules fall back to their
generic implementation or no-op, which is expected.

---

## Credits and licence

Forked from [KeystrokesMod](https://github.com/KeystrokesMod/KeystrokesMod) V5 by OFP, Fyu,
spiderfrog, Yario & Extazz, and qloha. Mixin work is an addition on top of that base.

GPL-3.0 — see [`LICENSE`](LICENSE). Upstream KeystrokesMod is © xia__mc.