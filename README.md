# Cypher

A Minecraft **1.8.9** Forge utility client, forked from [KeystrokesMod](https://github.com/KeystrokesMod/KeystrokesMod) V5.

This is the complete source tree. Build it with Gradle, drop the jar into `.minecraft/mods`, and the
client attaches through Forge's mixin system — no launcher patching, no separate core mod.

- **Target**: Minecraft 1.8.9 / Forge `11.15.1.2318-1.8.9`
- **Language**: Java 8 (see [JDK 8 is mandatory](#jdk-8-is-mandatory))
- **Modules**: 94 registered across 8 categories (combat, render, movement, player, world, minigames, legit, trash)
- **Arch**: mixin-injected event bus + reflective utility layer + runtime script engine

---

## Contents

**Start here**

- [Quick start](#quick-start)
- [JDK 8 is mandatory](#jdk-8-is-mandatory)
- [Repo layout](#repo-layout)
- [Building](#building)
- [Installing](#installing)

**For module authors**

- [The module lifecycle](#the-module-lifecycle)
- [Writing your first module](#writing-your-first-module)
- [Settings](#settings)
- [Sub-modes](#sub-modes)
- [The event bus](#the-event-bus)
- [Event reference](#event-reference)
- [Utility API](#utility-api)
- [Adding a mixin](#adding-a-mixin)
- [Click GUI internals](#click-gui-internals)
- [Scripting](#scripting)

**Reference**

- [Commands](#commands)
- [Files it writes](#files-it-writes)
- [Module list](#module-list)
- [Notable modules](#notable-modules)
- [Dependencies](#dependencies)
- [Known gotchas](#known-gotchas)
- [Credits and licence](#credits-and-licence)

---

## Quick start

```powershell
# 1. Point at a JDK 8 (session-scoped)
$env:JAVA_HOME="$env:USERPROFILE\Downloads\jdk8u504-b01"
$env:Path="$env:JAVA_HOME\bin;$env:Path"
java -version          # must print 1.8

# 2. Build
.\gradlew.bat build --offline      # -> build\libs\cypher-v2.jar

# 3. Install
Copy-Item build\libs\cypher-v2.jar "$env:APPDATA\.minecraft\mods\"
```

Then launch Minecraft with Forge `1.8.9-11.15.1.2318`, and press **`6`** for the click GUI.

For a dev loop, `.\gradlew.bat runClient` launches a dev instance with the client already loaded —
much faster than rebuilding and copying the jar each time.

---

## JDK 8 is mandatory

Two independent reasons, both fatal:

1. `build.gradle` pins `sourceCompatibility`/`targetCompatibility` to `1.8`, and the mixin
   manifest declares `compatibilityLevel: JAVA_8`.
2. ForgeGradle 2.1 and Gradle 4.7 predate the module system. On a modern JDK the build dies
   during *plugin resolution*, before it reaches any of your code:

   ```
   * What went wrong:
   Could not create service of type ScriptPluginFactory using BuildScopeServices.createScriptPluginFactory()
   ```

   That error has nothing to do with your code — it means "wrong Java". Point `JAVA_HOME` at a
   JDK 8 install and it disappears.

At runtime you also need a **JDK, not a JRE**, if you use the script engine: it calls
`ToolProvider.getSystemJavaCompiler()` to compile scripts on load. See [Scripting](#scripting).

---

## Repo layout

```
.
├── build.gradle                    ForgeGradle 2.1, MixinGradle 0.6, Lombok 1.18.22
├── gradle/wrapper/                 Gradle 4.7 wrapper (jar is committed — the build needs it)
├── libraries/                      3 jars embedded into the output (also committed)
├── .github/workflows/gradle.yml    CI: JDK 8, ./gradlew build, artifact upload
├── dependencies.txt                generated dependency dump
├── src/main/java/keystrokesmod/
│   ├── Client.java                 @Mod entry point. Owns the event bus, dispatch, managers
│   ├── Const.java                  NAME / VERSION / VERSION_URL / CHANGELOG
│   ├── anticrack/                  anti-crack stub
│   ├── clickgui/                   GuiScreen + component tree (13 files)
│   ├── dynamic/                    Dynamic interface (init/exit lifecycle)
│   ├── event/                      46 event classes in 5 groups
│   ├── eventbus/                   EventBus, EventDispatcher, CancellableEvent, @EventListener
│   ├── keystroke/                  WASD + mouse overlay, its config screen, /keystrokesmod
│   ├── mixins/
│   │   ├── MixinLoader.java        IFMLLoadingPlugin — mixin bootstrap
│   │   └── impl/                   57 mixin classes (client/entity/gui/network/render/world/event)
│   ├── module/
│   │   ├── Module.java             base class: state, bind, settings, lifecycle
│   │   ├── ModuleManager.java      registration list — the source of truth for what ships
│   │   ├── setting/                Setting base + 8 implementations + ModeOnly helper
│   │   └── impl/                   11 category packages
│   ├── performance/                FastLightUpdater (block light updates off the main thread)
│   ├── script/                     runtime Java script engine (compile, load, invoke)
│   └── utility/                    Utils, RotationUtils, MoveUtil, Reflection, render, fonts,
│                                   profiles, i18n, clicks, aim, packet, socks (23 files)
└── src/main/resources/
    ├── mcmod.info                  Forge mod metadata (stale — see gotchas)
    ├── mixins.cypher.json          mixin manifest, 50 client mixins + refmap name
    └── assets/keystrokesmod/       fonts, i18n, images, shaders, sounds, stafflists, textures
```

### Why some jars are committed

`.gitignore` ignores `*.jar` so build output never lands in history. Two paths are whitelisted
because the build genuinely cannot run without them:

- `gradle/wrapper/gradle-wrapper.jar` — without it `./gradlew` cannot bootstrap itself
- `libraries/*.jar` — `build.gradle` references these by relative path via `implementation files(...)`

`build/` and `mods/` stay ignored. If you ever swap those libraries for a download task, remove
the whitelist lines rather than leaving them behind as dead config.

---

## Building

| Command | What it does |
|---|---|
| `.\gradlew.bat compileJava --offline` | Fast type-check, no jar. Use this in a dev loop |
| `.\gradlew.bat build --offline` | Full build → `build\libs\cypher-v2.jar` |
| `.\gradlew.bat runClient` | Launch a dev instance with the client loaded |
| `.\gradlew.bat clean build` | Wipe `build/` first — use when a mixin refmap looks stale |
| `.\gradlew.bat jar` | Jar only, skips the reobf/sources chain |
| `.\gradlew.bat copyDep` | Dump the runtime classpath into `dependencies/` |
| `.\gradlew.bat --stop` | Kill the Gradle daemon |

`--offline` works once ForgeGradle and the mixin deps are in `~/.gradle`. The first build always
needs network access.

**Output**: `build/libs/cypher-v2.jar` — one self-contained jar. The three `libraries/` jars are
exploded into it via the `embed` configuration, so there is nothing else to install.

### Troubleshooting

**`Could not create service of type ScriptPluginFactory`** — wrong Java. `java -version` must say 1.8.

**`libraries/*.jar` is "in use" and cannot be replaced** — a Gradle daemon holds the jar open.
Run `.\gradlew.bat --stop`, or kill the leftover `java.exe`. This bites hardest on Windows, where
a locked file cannot be overwritten by the next build either.

**Mixin injection fails at runtime, or a module is silently inert** — the refmap went stale.
`mixins.cypher.json` points at `mixins.cypher.refmap.json`, generated at build time. If you moved
an injection to a different method, run `clean build`.

---

## Installing

Copy `build/libs/cypher-v2.jar` into `.minecraft/mods` alongside Forge `1.8.9-11.15.1.2318`.
That is the entire install.

- Back up any existing client jar — they replace each other, only one can load.
- `Client.java` declares `modid = "fullbright"`. That is what Forge uses for its bookkeeping;
  cosmetic only, and unrelated to `mcmod.info`.
- Client-side. Network traffic only where a module explicitly does it (Hypixel API, OpenAI,
  Discord) — see [Known gotchas](#known-gotchas).

---

## The module lifecycle

Everything shippable is a subclass of `keystrokesmod.module.Module`. The base class is **not
abstract and has no abstract methods** — you override only what you need.

### State

```java
Module.isEnabled()          // Lombok @Getter on `enabled`
Module.setEnabled(boolean)
Module.hidden               // @Getter/@Setter — hides from the HUD bind list, NOT the GUI
Module.canBeEnabled         // public field, set directly
Module.canBeEnabled()       // final method — also false when the module's script failed
Module.ignoreOnSave         // public field — skip this module when saving profiles
Module.moduleCategory()     // the category accessor (note: NOT getCategory())
Module.getName()            // immutable ctor arg
Module.getPrettyName()      // i18n + `.rename` override aware
Module.getInfo()            // short right-hand status string; override this
Module.getToolTip()         // shown on hover
Module.getKeycode()         // 0 = unbound; >= 1000 means "mouse button (code - 1000)"
Module.getSettings()        // ArrayList<Setting>, registration order preserved
```

### Constructors

```java
super(name, category)
super(name, category, toolTip)
super(name, category, keycode)
super(name, category, keycode, toolTip)   // terminal
```

> **Known defect**: the 2-arg `super(name, category)` overload at `Module.java:68` calls
> `this(name, category, null)`, which resolves to the `String toolTip` overload with a `null`
> tooltip. It compiles and works, but a `null` tooltip can NPE in `Component.drawScreen()` when
> hovered. Prefer `super(name, category, (String) null)` if you want no tooltip at all, and prefer
> a real tooltip string anyway — most modules have one.

Constructing a module increments `Client.moduleCounter` **unless** the instance is a `SubMode`.
The constructor also assigns the `protected static mc` field, so `mc` is usable from any subclass.

### Overridable hooks

```java
onEnable()      throws Throwable   // called from enable(), after bus registration
onDisable()     throws Throwable   // called from disable(), before unregistration
onUpdate()      throws Throwable   // every tick, if enabled — see Client.onTick(PreTickEvent)
guiUpdate()     throws Throwable   // every tick, but ONLY while a ClickGui is open
guiButtonToggled(ButtonSetting b)  // a method-button ButtonSetting was clicked
getInfo()                         // status string in the GUI
getRawPrettyName() / getRawPrettyInfo()
```

There is **no** `onRender2DEvent()` / `onRender3DEvent()` / `onPreUpdate()`. Rendering and
per-tick work are done by registering `@EventListener` methods — see
[The event bus](#the-event-bus).

### Final methods you must not override

`enable()`, `disable()` and `canBeEnabled()` are `final`. They do the bookkeeping (bus
registration, notification, toggle sound) and then call your `onEnable()`/`onDisable()`.

`enable()`:
1. returns early if `!canBeEnabled()` or already enabled
2. sets `enabled = true`, adds itself to `ModuleManager.organizedModules`
3. routes to `scriptManager` if it is a script, otherwise `EVENT_BUS.register(this)` + `onEnable()`
4. wraps the whole body in try/catch → `Utils.handleException`

`toggle()` additionally plays the toggle sound and fires a notification, both gated on
settings in the `Settings` / `Notifications` modules.

### Keybind handling

`keybind()` is called for every module where `canBeEnabled()`, **only when `mc.currentScreen == null`**.
It toggles on the *rising edge* of the key so holding a bind does not strobe the module. A keycode
`>= 1000` is interpreted as a mouse button (`keycode - 1000`). An exception inside the check
zeroes the bind rather than spamming errors.

---

## Writing your first module

1. Create `src/main/java/keystrokesmod/module/impl/<category>/YourModule.java`.
2. Extend `Module`, call `super(...)`, register settings.
3. Do work in `onUpdate()` or an `@EventListener` method.
4. Add one line to `ModuleManager.register()`.

A minimal working example:

```java
package keystrokesmod.module.impl.movement;

import keystrokesmod.module.Module;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.SliderSetting;

public class ExampleModule extends Module {
    private final ButtonSetting enabled = new ButtonSetting("Enabled", true);
    private final SliderSetting speed = new SliderSetting("Speed", 1.0, 0.1, 3.0, 0.1);

    public ExampleModule() {
        super("Example", category.movement, "Shows the shape of a module.");
        registerSetting(enabled);
        registerSetting(speed);
    }

    @Override
    public void onEnable() {
        // subscribe to the bus here if you need events
    }

    @Override
    public void onUpdate() {
        if (enabled.isToggled()) {
            Utils.setSpeed(speed.getInput());
        }
    }

    @Override
    public String getInfo() {
        return String.format("%.1f", speed.getInput());
    }
}
```

Then in `ModuleManager.register()`, inside the matching `// movement` block:

```java
this.addModule(new ExampleModule());
```

That single line is all that is required. The click GUI row, keybind handling, profile
persistence, search, export/import and HUD entry are all derived from it. `register()` sorts the
final list by `getPrettyName()`, so declaration order does **not** determine GUI order.

---

## Settings

All settings extend `keystrokesmod.module.setting.Setting`, which has exactly **one** abstract
method: `loadProfile(JsonObject)`. Types that also implement `InputSetting` participate in the
shared persistence path automatically.

| Class | Use for | Notes |
|---|---|---|
| `ButtonSetting` | boolean toggle, or a "run this" action | `Runnable method` ctor makes it an action button (GUI shows `[=]`, never persisted) |
| `ModeSetting` | enum-like choice | `getInput()` returns the **index widened to double** — cast it |
| `SliderSetting` | numeric range | clamps to `[min, max]` and snaps to the `intervals` grid |
| `ColorSetting` | packed ARGB int | opens the HSV picker in the GUI; alpha lives in the top byte |
| `DescriptionSetting` | static explanatory text | `loadProfile` is a deliberate no-op |
| `ModeValue` | sub-mode groups | see [Sub-modes](#sub-modes) |
| `SubMode` / `LiteralSubMode` | a mode that owns its own settings | extends `Module`, not `Setting` |

### The `ModeSetting` cast trap

`ModeSetting` implements `InputSetting`, whose `getInput()` returns `double` — so the selected
option comes back as `1.0`, not `1`. **Always cast:**

```java
int idx = (int) mode.getInput();               // correct
String name = mode.getPrettyOptions()[idx];    // correct
// String name = mode.getPrettyOptions()[mode.getInput()];   // does not compile
```

Real examples in-tree: `ModeComponent.java:30`, `ClickGui.java:104`, `ClientTheme.java:54`,
`Gui.java:30`, `Settings.java:51`.

### Conditional visibility

Every setting takes a `Supplier<Boolean> visibleCheck` in its longer constructors, and
`setting.visibleCheck` is a public mutable field. Use the `ModeOnly` helper rather than writing
lambdas by hand — it wraps an `InputSetting` and a set of active mode indices:

```java
// visible only when "Mode" is index 1 or 2
new SliderSetting("Range", 4.0, 1.0, 6.0, 0.5, new ModeOnly(mode, 1, 2))

// and additionally gated on another button
new ModeOnly(mode, 1, 2).extend(someButton)

// the inverse — visible only when NOT one of those modes
new ModeOnly(mode, 1, 2).reserve()
```

`ModeOnly` also has a constructor matching `ModeValue` submodes **by name**:

```java
new ModeOnly(colorMode, "Distance", "Health")
```

### Registering and unregistering

```java
registerSetting(Setting)                    // single
registerSetting(Setting...)                 // varargs
registerSetting(Iterable<Setting>)          // for a collection
unregisterSetting(Setting)
```

`registerSetting` is `synchronized` and throws `RuntimeException` on a duplicate (tracked in a
`WeakHashSet`). It also calls `setting.setParent(this)`, which is what makes profile saving work.

---

## Sub-modes

`ModeValue` is the mechanism behind `ESP`'s four draw styles and four colour rules. It is a
`Setting` *and* an `InputSetting`, so it looks like a mode dropdown but its options are full
`Module` instances that carry their own settings.

```java
private final ModeValue mode;
private final ModeValue colorMode;

public ESP() {
    super("ESP", category.render, "See entities through walls.");

    registerSetting(mode = new ModeValue("Mode", this)
            .add(new EspBoxMode(this))
            .add(new Esp2DMode(this))
            .add(new Esp2DMode(this))     // each may declare its own settings
    );

    registerSetting(colorMode = new ModeValue("ColorMode", this)
            .add(new EspDistanceColorMode(this))
            .add(new EspHealthColorMode(this))
    );
}
```

How `add()` behaves — this is the part that surprises people:

1. Registers the submode with `ModuleManager` via `subMode.register()`.
2. Rewrites each of the submode's settings' `visibleCheck` to
   `selectedSubmode == thisSubmode && originalCheck()`, and marks them `viewOnly = true`.
3. Queues them so `setParent()` forwards them to the **real** parent module.

That is why a submode's settings do not need any manual GUI wiring, and why they persist with
the parent module rather than as separate entities.

### The `SubMode` contract

```java
public class EspBoxMode extends EspMode {          // EspMode extends SubMode<ESP>
    public EspBoxMode(ESP parent) {
        super("Box", parent);
        registerSetting(new ButtonSetting("Fill", false));
    }

    @Override public void onRender3D(Render3DEvent e) { /* ... */ }
}
```

- `SubMode<T extends Module>` holds `public final T parent`.
- Its `getName()` is `"Parent$name"`, and its `moduleCategory()` equals the parent's.
- `Module`'s constructor skips `moduleCounter++` for submodes.
- `CategoryComponent` skips submodes when listing a category, so they never appear as their own row.

Drive the active submode from the parent:

```java
EspMode active = (EspMode) mode.getSelected();   // safe cast — add() only accepts SubMode<?>
active.render(entity, color);
```

`ModeValue` also exposes `getSubModeValues()`, `getSelected()`, `setDefaultValue(String)`,
`nextValue()`, `prevValue()`, `enable()`, `disable()`, and `getIndexInSetting()`.
Selecting a value disables the previous submode and enables the new one, which is why `ESP`
calls `mode.enable()` / `colorMode.enable()` in `onEnable()` and the matching calls in
`onDisable()`.

---

## The event bus

`Client.EVENT_BUS` is a `public static final EventBus`, field-initialised at class load.
Modules do not touch it directly — `Module.enable()` registers them and `Module.disable()`
unregisters them, which is why an `@EventListener` method is dead the instant the module is
disabled.

`EventDispatcher` bridges Forge's bus to the internal one and is initialised last in
`Client.init()`. Mixins post the events; nothing in `Client` or `Module` calls `post()` directly.

### Handler shape

```java
@EventListener                              // priority defaults to 0
public void onSomething(SomeEvent event) { }

@EventListener(priority = -1)                // runs late
public void onRotation(RotationEvent event) { }
```

Rules the bus enforces:

- A handler method must take **exactly one** parameter, and it must be an `Event` subtype.
  Anything else throws `InvalidParameterException` at registration time.
- `register(Object)` walks the **entire class hierarchy**, so inherited `@EventListener`
  methods are picked up.
- Handlers are sorted by `priority()` **descending** — higher priority runs first.
- `post()` short-circuits when a `CancellableEvent` is cancelled: later handlers never run.

### Cancellation

`CancellableEvent` is the abstract base for anything cancellable:

```java
public abstract class CancellableEvent extends Event {
    private boolean cancelled = false;   // @Getter -> isCancelled()
    public void cancel() { this.cancelled = true; }
}
```

Cancelling prevents lower-priority handlers from running. What the cancellation actually *does*
to the game depends on the posting mixin — check the mixin before assuming.

### Registration API

```java
Client.EVENT_BUS.register(this);                          // object: scan @EventListener methods
Client.EVENT_BUS.register(SomeClass.class);               // by class
Client.EVENT_BUS.register(EventType.class, consumer);     // inline lambda per event type
Client.EVENT_BUS.unregister(this);
Client.EVENT_BUS.post(event);
```

---

## Event reference

46 event classes across 5 groups. All live in `keystrokesmod.event.*`.

### `event.client`

| Event | Base | Payload / accessors |
|---|---|---|
| `PreTickEvent` | `Event` | none. Posted at HEAD of `Minecraft.runTick`. Drives `Client.onTick` → every `onUpdate()` |
| `ClickEvent` | `CancellableEvent` | click coordinates |
| `RightClickEvent` | `CancellableEvent` | |
| `MouseEvent` | `CancellableEvent` | `getX/getY/getDx/getDy/getDwheel()`, `getButton()`, `isButtonstate()`, `getNanoseconds()` |

### `event.player`

| Event | Base | Payload / accessors |
|---|---|---|
| `PreUpdateEvent` | `CancellableEvent` | none. The main per-tick hook for combat logic |
| `PostUpdateEvent` | `CancellableEvent` | |
| `PreMotionEvent` / `PostMotionEvent` | `Event` / `Event` | posted around motion packets |
| `PreMoveEvent` / `MoveEvent` | `Event` / `CancellableEvent` | `MoveEvent`: `getX()`, `getY()`, `getZ()` |
| `MoveInputEvent` | `Event` | `getForward()`, `getStrafe()`, `isJump()`, `isSneak()`, `getSneakSlowDown()`; has `cancel()` |
| `PrePlayerInputEvent` / `PostPlayerInputEvent` | `Event` | input-layer hooks |
| `RotationEvent` | `Event` | `getYaw()`, `getPitch()`, `getMoveFix()`, `setYaw(float)`, `setPitch(float)`, `isSet()`, `isSmoothBack()`, `noSmoothBack()` |
| `PreVelocityEvent` | `CancellableEvent` | `getMotionX()`, `getMotionY()`, `getMotionZ()` (ints) |
| `PostVelocityEvent` | `Event` | none. Fires after the server-applied motion lands |
| `PreAttackEvent` | `CancellableEvent` | `getEntity()` |
| `DamageEvent` | `CancellableEvent` | |
| `JumpEvent`, `SprintEvent`, `StepEvent`, `SafeWalkEvent`, `ScaffoldPlaceEvent` | `Event` / `CancellableEvent` | |

`RotationEvent` is the mechanism for **silent** rotation: set yaw/pitch on the event rather than
on `mc.thePlayer`, and the camera keeps whatever the mouse set while the server sees the aura
angle. Call `noSmoothBack()` to stop the client easing back to the mouse angle after the packet.
`setMoveFix(RotationHandler.MoveFix)` selects the movement-correction strategy.

### `event.network`

| Event | Base | Payload / accessors |
|---|---|---|
| `SendPacketEvent` | `CancellableEvent` | `getPacket()` |
| `ReceivePacketEvent` | `CancellableEvent` | `getPacket()` |
| `AttackEntityEvent` | `CancellableEvent` | `getTarget()` |
| `ClientBrandEvent`, `ClientChatReceivedEvent`, `PreConnectEvent` | `Event` / `CancellableEvent` | |

### `event.render`

| Event | Base | Payload |
|---|---|---|
| `Render2DEvent` | `Event` | `getPartialTicks()` |
| `Render3DEvent` | `Event` | `getPartialTicks()` |
| `PreRenderPlayerEvent`, `PostRenderPlayerEvent`, `PreRenderNameTag` | `Event` | entity |
| `FOVUpdateEvent`, `EyeHeightEvent`, `SwingAnimationEvent`, `RenderItemEvent`, `RenderContainerEvent`, `DrawBlockHighlightEvent` | mixed | |

`Render2DEvent` is posted after `GuiIngame.renderGameOverlay(F)V`; `Render3DEvent` at the RETURN
of `EntityRenderer.renderWorldPass`. Both carry partial ticks — use it for interpolation:

```java
double x = entity.lastTickPosX + (entity.posX - entity.lastTickPosX) * partialTicks;
```

### `event.world`

`BlockAABBEvent`, `BlockPlaceEvent`, `BlockWebEvent`, `EntityJoinWorldEvent`,
`PushOutOfBlockEvent`, `WorldChangeEvent` — mostly `CancellableEvent`.

---

## Utility API

### `Utils` — the ones you will actually call

```java
Utils.nullCheck()                 // TRUE when player AND world are valid. Reads inverted!
Utils.randomizeDouble(min, max)   // random in range
Utils.randomizeInt(min, max)
Utils.randomizeBoolean()
Utils.correctValue(minSlider, maxSlider)   // keep a min/max slider pair sane
Utils.sendMessage(text)          // prefixed module chat
Utils.sendRawMessage(text)       // no prefix
Utils.sendModuleMessage(module, text)
Utils.sendDebugMessage(text)

Utils.attackEntity(entity, clientSwing)   // attack, optionally swinging the arm
Utils.attackEntityNoSwing(entity)
Utils.sendClick(button, state)            // synthetic mouse click
Utils.playerSwing()

Utils.inFov(fov, entity)
Utils.inFov(fov, self, target)
Utils.holdingSword() / Utils.holdingWeapon()
Utils.isFriended(entityOrName) / Utils.isEnemy(entityOrName) / Utils.isTeamMate(entity)
Utils.isHypixel() / Utils.isSkyWars() / Utils.isCraftiGames()
Utils.getEyePos()                 // script Vec3
Utils.getTimer()                  // client Timer; set timerSpeed for packet-level slowmo
Utils.getKeyName(keycode) / Utils.getKeyCode(name)
Utils.setMouseButtonState(button, held)
Utils.getCompleteHealth(entityLivingBase)
Utils.getColorForHealth(health)
Utils.getChroma(speed, delay...)   // time-based HSV rainbow
Utils.rnd(value, decimals) / Utils.rnd / Utils.limit / Utils.clamp
Utils.handleException(throwable[, action[, where]])
```

> **`Utils.nullCheck()` returns `true` when the player and world are *valid*.** The name reads
> backwards and it has silently broken several modules. If a module appears inert, check this guard
> first.

### `RotationUtils`

```java
RotationUtils.getRotations(entity)                 // float[]{yaw, pitch}
RotationUtils.getRotations(blockPos)
RotationUtils.getRotationsPredicated(entity, ticks)
RotationUtils.rayCast(distance, yaw, pitch)        // MovingObjectPosition
RotationUtils.rayCastStrict(yaw, pitch, range)
RotationUtils.rayCastIgnoreWall(yaw, pitch, target)
RotationUtils.getNearestPoint(bbox, vec3)
RotationUtils.normalize(yaw)
RotationUtils.angle(yaw, pitch)
RotationUtils.getVectorForRotation(pitch, yaw)
RotationUtils.setRenderYaw(yaw)
```

### `aim.AimSimulator` — why rotations look human

```java
AimSimulator.rotMove(target, current, maxDiff)                              // no GCD
AimSimulator.rotMove(target, current, maxDiff, gcd, accuracy)              // with GCD
AimSimulator.getGCD()                                                      // sensitivity-derived
AimSimulator.yawEquals(y1, y2)
```

`getGCD()` returns a value derived from mouse sensitivity:
`f = sensitivity * 0.6 + 0.2`, then `f³ * 8 * 0.15`. Servers reconstruct the angle the mouse could
physically have produced from that granularity, so **a rotation that is not a multiple of the GCD
is the most obvious tell**. `LBAura` quantises through this on purpose; `KillAura` does not do so
uniformly. If you write a rotation-based module and want it to hold up, route it through `rotMove`.

`rotMove` also applies an over-move when the remaining delta is small — it decelerates into the
target instead of snapping, which is what stops the last few degrees from being machine-precise.

### `RenderUtils` / `ColorUtils`

```java
RenderUtils.drawRect(left, top, right, bottom, color)
RenderUtils.drawRect2(x, y, width, height, color)
RenderUtils.drawBoundingBox(bbox, r, g, b[, a])
RenderUtils.glColor(int) / glColor(r, g, b, a)
RenderUtils.drawToolTip(text, x, y)
RenderUtils.renderBlock(blockPos, color, outline, shade)

ColorUtils.setColor(color) / setColor(color, alpha) / resetColor()
ColorUtils.colorFromInt(int)
ColorUtils.interpolateColorC(a, b, amount)
ColorUtils.blend(a, b[, ratio])
ColorUtils.reAlpha(color, alpha)
ColorUtils.getColorFromCode(text) / stripColor(text)
```

For 2D projection in `Render3DEvent`, use `RenderUtils`-style helpers or project the eight bounding
box corners manually with the current projection matrix. The bounding-box corners must be
translated by `renderManager.viewerPosX/Y/Z` first, or the box will drift as the camera moves.

### `MoveUtil`, `PacketUtils`, `Reflection`

```java
MoveUtil.predictedPos(target, motion, from, ticks)
PacketUtils.sendPacket(packet) / sendPacketNoEvent(packet)
Reflection.getFields(); Reflection.getMethods(); Reflection.setKeyBindings();
Reflection.getFields().get("someName").setAccessible(true)
```

`Reflection` is populated once during `Client.init()` and is how the client reaches private
vanilla fields. `ReflectionUtils` is the lower-level helper. If a field name is missing, check
whether `Client.init()` runs before your module is constructed — it does not.

---

## Adding a mixin

57 mixin classes live under `mixins/impl/`, grouped as: `client` 10, `network` 13, `gui` 10,
`entity` 8, `render` 9, `world` 6, `event` 1.

The manifest (`src/main/resources/mixins.cypher.json`) currently lists **50 client mixins** and
declares:

```json
{ "package": "keystrokesmod.mixins.impl",
  "compatibilityLevel": "JAVA_8",
  "refmap": "mixins.cypher.refmap.json",
  "client": [ ... ] }
```

`MixinLoader` is wired in by `build.gradle`, not by Forge discovery:

```gradle
clientJvmArgs += '-Dfml.coreMods.load=keystrokesmod.mixins.MixinLoader'
```

It calls `MixinBootstrap.init()`, adds the configuration, and pins the side to `CLIENT`.

### Three places to touch

1. **The mixin class** in `mixins/impl/<group>/`.
2. **The manifest** — add the fully-qualified name to `mixins.cypher.json`.
3. **The refmap** — regenerate with `clean build` if the injection targets obfuscated names.

`post()` from `Client.EVENT_BUS` is what most mixins do:

```java
@Inject(method = "runTick", at = @At("HEAD"))
private void onPreTick() {
    Client.EVENT_BUS.post(new PreTickEvent());
}
```

Because mappings are `stable_20`, `method =` takes the *deobfuscated* name. `defaultObfuscationEnv
searge` lets the refmap translate it at build time.

---

## Click GUI internals

`ClickGui extends GuiScreen`. Thirteen files under `clickgui/`.

### Design system

Every surface — category panels, module rows, sliders, toggle pills, HUD rows, the watermark —
draws through `utility/render/Glass`. It is the single place radii, fills and accent colour are
decided, and the reason the UI reads as one client rather than several stitched together.

- **Tokens** — `PANEL_GLASS` / `PANEL_SOLID`, `INSET`, `HOVER`, `LINE`, `TEXT`, `TEXT_DIM`, plus
  `RADIUS_PANEL` / `RADIUS_ROW` / `RADIUS_PILL`. Colours are deliberately low-contrast so the accent
  (always the user's theme gradient via `Theme.getGradient`) carries the identity.
- **`Glass.card`** — shadow, optional blur, translucent fill, hairline edge, optional accent outline.
- **`Glass.surface` / `progress` / `pill` / `line`** — nested surfaces, slider fills, toggles.
- **Glass** reuses the existing `GaussianBlur` stencil path per panel, exactly as `MixinGuiButton`
  and `CypherNewTargetHUD` already did, and falls back to an opaque card when the blur shader is
  unavailable. Nothing is lost on a GPU that cannot compile it.
- **Radii scale with the GUI scale factor** (`Glass.radius`), because a 10px radius at scale 2 is a
  5px radius to the eye and reads as nearly square.

Four settings on the `Gui` module tune it rather than hardcoding the look: `Glass`, `Shadows`,
`Animations` and `Corner radius`.

The old per-component constants (`translucentBackground`, `regularOutline`, `NEW_TOGGLE_HOVER_COLOR`
and friends) and the `clientTheme` if/else branches that consumed them are gone from the drawing
path; a component that still references them is drawing outside the design system and should be
converted.


### Component tree

- `IComponent` — interface, all methods defaulted except `getParent()`
- `Component` — abstract base; hover/colour resolution, tooltip queuing
- `ModuleComponent` — one row per module (implements `IComponent` directly)
- `CategoryComponent` — a collapsible category panel; owns a `CopyOnWriteArrayList<ModuleComponent>`
- setting components: `SliderComponent`, `ButtonComponent`, `ModeComponent`, `ModeValueComponent`,
  `ColorComponent`, `DescriptionComponent`
- `BindComponent` — the keybind row (never produced by `fromSetting`; `ModuleComponent` appends it)

### Adding a new setting type

`Component.fromSetting` is a hard-coded dispatch chain covering exactly six types
(`SliderSetting`, `ButtonSetting`, `DescriptionSetting`, `ModeSetting`, `ModeValue`,
`ColorSetting`) and throws `NoSuchElementException` otherwise. To support a seventh you must:

1. Make it extend `Setting` and implement `loadProfile`.
2. Write a `Component` subclass (8 px hover row, `onDrawScreen`, `onClick`, `render`).
3. Add a branch to `Component.fromSetting`.

There is no plugin hook — the dispatch is a plain `if` chain.

### Row layout

`ModuleComponent.updateSetting()` starts at `y + 12` and steps **12 px** per setting, except
**sliders which are 16 px**. `BindComponent` is 16 px and appended last. Invisible settings are
skipped during re-layout but still occupy a slot if visibility changes at draw time — override
`isVisible()` correctly or you will get a blank gap.

### Interaction

| Action | Result |
|---|---|
| Left-click a module row | Toggle it |
| Right-click a module row | Toggle HUD `hidden` (blocked for `category.profiles`) |
| Left-click a bind row | Arm bind capture, then press a key |
| Mouse button 3+ on a bind row | Bind that mouse button (stored as `button + 1000`) |
| `ESC` or `0` while capturing | Clear the bind, or restore `54` for `Gui` |
| Left-click a color swatch | Open `ColorPickerScreen` (blocking, HSV, alpha bar) |
| Left/right-click a mode | Next / previous option; sneak reverses |
| Wheel over the GUI | Smooth-scroll the category stack |
| `ESC` | Close |

`ClickGui` maintains `clickHistory`; the category you last touched is moved to the end of the list
so it draws on top. Every category that has at least one module gets a panel in the constructor
(`profiles` and `scripts` are created empty and populated later by `ProfileManager`/`ScriptManager`).
Panels start at `resetPosition()` positions and are re-arranged by `autoArrange()` on open when the
Gui setting is enabled.

> `ClickGui.onGuiClosed()` is declared but never invoked. Do not rely on it as a lifecycle hook;
> `ModuleComponent.onGuiClosed()` is the one that actually fires.

---

## Scripting

`.minecraft/keystrokes/scripts/*.java` are compiled at load and appear in the click GUI under
their own **Scripts** category, next to **Profiles**. Each script becomes a bindable, toggleable
module.

### Requirements and mechanics

- Needs a **JDK** at runtime — `ToolProvider.getSystemJavaCompiler()` returns `null` on a JRE,
  and `Manager` reports "Compiler error, JDK not found".
- Compiled into `%TEMP%/cmF2ZW5fc2NyaXB0cw`, cleaned on launch. Not yours to edit.
- Your source is wrapped: the engine prepends a fixed import list, then
  `import keystrokesmod.script.classes.*;`, `...packets.clientbound.*;`, `...packets.serverbound.*;`,
  and wraps the body in `public class sc_<name>_<random5> extends ScriptDefaults`.
  Line numbers in error messages are corrected for that offset.
- The compiled class is loaded in a `URLClassLoader` parented to `Launch.classLoader`.
- Scripts are registered via `ModuleManager.addModule` like everything else, and `Module.enable()`
  routes them to `ScriptManager.onEnable()` instead of the event bus.

### What a script gets

Everything on `ScriptDefaults`, grouped into static nested classes:

```java
client.getPlayer(), client.getWorld(), client.getMotion(), client.getFPS(), client.getSlot()
client.setSlot(int), client.setSneak(bool), client.setSprinting(bool), client.jump(), client.swing()
client.getScreen(), client.getServerIP(), client.setSpeed(double), client.setTimer(float)
client.isFriend(Entity), client.isEnemy(Entity), client.raycastBlock(d), client.raycastEntity(d)
client.getRotationsToEntity(e), client.getRotationsToBlock(v)
client.getDisplaySize(), client.getFontWidth(s), client.playSound(name, vol, pitch)

client.inventory.click(slot, button, mode), getChest(), getChestSize(), getStackInSlot(i)
client.keybinds.isPressed("keyAttack"), setPressed("keySprint", true)
client.render.text(s, x, y, scale, color, shadow), rect(...), line2D(...), player(e, ...)
client.util.strip(s), round(d, n), randomInt(a,b), randomDouble(a,b)

modules.getModule(name), getSetting(module, name)
modules.enable(name), modules.disable(name), modules.isEnabled(name)
modules.getButton(mod, name), getSlider(mod, name), setSlider(mod, name, v), setMode(...)
modules.registerButton/registerSlider/registerMode(name, ...)
modules.getKillAuraTarget(), getBedAuraPosition(), getBedAuraProgress()

reflection            // extends Reflection — all reflective fields
bridge                // cross-script calls
world, Vec3, Entity, Block, ItemStack, TileEntity, Json, NetworkPlayer, PlayerState
CPacket and the serverbound/clientbound packet wrappers (C01..C10, S3E, S12, S27, SPacket)
```

### Script module hooks

The engine reflectively invokes methods by name and arity:

- `onEnable()` / `onDisable()` — lifecycle
- anything else you define is callable via `ScriptManager.invoke(name, module, args...)`
- `getFloat(name, args...)` returns `float[]`, `getBoolean(name, args...)` returns 1/0/-1

Because lookup is by name and parameter count, a typo in a script method name fails silently and
returns a default. Add a `Bridge` call or log through `client.print` while developing.

---

## Commands

Typed in chat behind an **identifier** — `.`, `#` or `@`, switchable in `Command chat`.
Assumes `.` below. `.help` prints the in-game list.

| Command | Effect |
|---|---|
| `.bind <module> <key>` | Bind a key, e.g. `.bind Fly R` |
| `.binds` | List every module with a bind |
| `.hide <module>` / `.show <module>` | Toggle HUD visibility |
| `.rename <module> <name> [info]` | Override display name and info |
| `.panic` | Disable every enabled module |
| `.profiles` / `.p` | List profiles |
| `.profiles save <name>` | Save state (2–10 alphanumeric chars) |
| `.profiles load <name>` / `.profiles remove <name>` | Load / delete |
| `.export <module>` / `.import <module>` | Copy settings to clipboard JSON / load back |
| `.resetgui` | Reset click GUI position |
| `.folder` | Open `.minecraft/keystrokes/` |
| `.clientname <name>` | Override watermark text |
| `.clientspoofer <brand>` | Spoofed client brand string |
| `.killmessage <text>` / `.fakechat <text>` | Set those strings |
| `.clear` / `.debug` / `.ping` / `.update` | Log clear, debug renderer, ping, updater |
| `.friend <name\|clear>` (`.f`) / `.enemy <name\|clear>` (`.e`) | Friend / enemy lists |
| `.proxy list\|add\|remove\|clear` | Manage `proxies.txt` |
| `.setkey <hypixel key>` | Validate and hold a Hypixel API key in memory |
| `.duels <player>` | Fetch Duels stats (W/L, WLR, winstreak, threat) |
| `.chat gpt <prompt>` / `.chat gpt setkey <apikey>` | ChatGPT integration |

Vanilla command `/keystrokesmod` opens the overlay's own config screen.

---

## Files it writes

Everything under one folder in your game directory:

```
.minecraft/keystrokes/
├── profiles/           one .json per profile, autosaved every 2 min and on world change
├── scripts/            your Java scripts
├── customCapes/        capes for CustomCape
├── clickPatterns/      recordings for RecordClick
└── proxies.txt         SOCKS5 proxies for IPTest
```

A `default` profile is created on first launch. Deleting the `keystrokes` folder resets every
setting, bind and profile. Safe to delete while the game is closed.

---

## Module list

**98 modules across 8 categories.** The old `legit` bucket (27 modules) was sorted into the real
categories below; every other pre-existing module now sits in `trash`. Nothing was deleted — the
search box in the click GUI still finds everything. Four modules are enabled on startup:
`AntiBot`, `Command chat`, `ClientTheme`, `Optimize` (all in `trash`).

**combat (15)** — BackTrack, BlockPvP, BowAim, Critz, DelayKB, Freeze, JumpReset, LegitAura,
MurderMysteryV2, RightSpamLB, TriggerBot, VelocityLB, VelocityNew, WTap

**render (14)** — ArmorStandChams, EntityESP, EspCorners, FirstPersonSpeedVisuals, FreecamLB,
Freelook, GeneratorESP, Info, ItemESP, ItemPhysics, ModuleNotification, NametagsLB, SlowSwing,
TracersLB

**movement (6)** — BHop, Phase, RepeatLB, SafewalkLB, SprintLB, ToggleSprint

**player (1)** — AutoMine

**world (6)** — AutoParkour, AutoTower, BedBreakerLB, BedDefenderLB, CoverWall, GigaLB

**minigames (1)** — Murder Mystery

**trash (59)** — every module that was not part of the curated `legit` set, kept as-is:
AutoClicker, KillAura, LBAura, RageBot, Reach, HitBox, HitSelect, Fly, Speed, Sprint, InvMove,
KeepSprint, LongJump, NoSlow, TargetStrafe, Scaffold, Tower, SafeWalk, BedAura, AntiBot, ESP,
Freecam, FreeLook, HUD, BedESP, ClientTheme, CustomCape, CustomFOV, CustomName, NoBackground,
NoCameraClip, NoHurtCam, Particles, PlayerESP, Potions, TargetHUD, Watermark, Gui, Settings,
Language, Notifications, Command chat, Command line, Optimize, Disabler, ClientSpoofer, ModSpoofer,
ExploitFixer, ViaVersionFix, ChatAI, KillMessage, RecordClick, RotationHandler, SlotHandler, Blink,
ChestStealer, Bed Wars, Duels Stats, HitLog.

> Category placement comes from each module's own `super(...)` call, not from the `//` comment
> above it in `ModuleManager.register()` — several comments are misleading. The `trash` panel is
> where the search box ends up finding anything you cannot see in the main categories.

### Written but not registered

These exist in source but have no `addModule(...)` line, so they never load: `AirStuck`,
`AntiVoid`, `AntiShuffle`, `Animations`, `FakeChat`. Add one line to `ModuleManager.register()` and
the GUI, binds and persistence pick it up with no other changes — but expect compile errors, since
they have not been maintained against the current API.

---

## Notable modules

### Presets — set one thing, ignore the rest

`Critz`, `Freeze`, `BackTrack` and `JumpReset` each open with a **Preset** dropdown
(`Legit` / `Balanced` / `Rage` / `Custom`) and an **Advanced** toggle. With `Advanced` off you only
see the preset plus the one behavioural choice that actually changes how the module feels (for
`Freeze`, `Mode: Freeze` vs `Slow`; for `JumpReset`, `Trigger`). Every numeric knob is hidden behind
`Advanced`, or behind `Custom`, which unlocks everything and stops the preset from overwriting your
values. Presets apply on the first GUI frame after selection (`guiUpdate`), and the constructor
defaults are the `Balanced` — or, for `Critz`, `Legit` — values, so the module is already usable
before the dropdown is ever touched.

This exists because the old `Freeze` and `BackTrack` shipped with every internal threshold visible at
once, and a wall of sliders reads as "broken" rather than "configurable". The three presets are
shapes, not skins: `Legit` never touches a packet or a check that would look unusual, `Balanced` is
the default working setup, `Rage` spends obviousness for effect.

### Critz

Vanilla only crits while genuinely falling. `Critz` covers the two ways a player misses that window:
on a grounded hit it jumps so the next swing is falling (`Auto`), or it cancels
`AttackEntityEvent`, holds the hit and replays it through `Utils.attackEntityNoSwing` on the first
tick that satisfies the crit predicate — releasing anyway after `Max wait` so a hit is never eaten.
The replay is guarded by a `replaying` flag, otherwise the module would re-enter its own attack event
and queue forever. `Sprint reset` drops the sprint flag on the replay for servers whose knockback
window cares.

### JumpReset

Fires a jump the tick you take knockback, so you leave the hit already moving forward with sprint
intact instead of sliding back. `PostVelocityEvent` arrives on netty, where calling `jump()` would
touch the player from the wrong thread, so netty only classifies the packet and raises a flag; the
jump itself is injected from `onUpdate`, which runs at `runTick` HEAD — the same window a spacebar
press lands in. It refuses to jump in mid-air, ignores the pure vertical impulse a fall produces
(damage, not a hit), and only fires with a live opponent in range. `Keep KB` below 100 scales the
horizontal knockback on the pre-velocity event, which is real reduction, not a cosmetic change.

### RepeatLB

A route recorder and replayer: walk the path once in `Record`, switch to `Replay`, and it walks
forever. A waypoint stores position, yaw, pitch and the jump/sneak/attack/use state of that tick, but
replay does not blind-fire the recorded inputs — that drifts within seconds on any server with
latency. Instead it steers the camera at the next waypoint every tick and presses forward, which
re-derives the movement vector continuously, while the recorded jump and sneak flags reproduce the
parts of the path that forward cannot infer. Movement is injected through `MoveInputEvent`, the same
seam `Scaffold` and the speed modules use, so no physical key binding is touched or restored.

Loop modes are `Once`, `Cycle` and `Ping-pong` (the shape most grind routes want). Waypoints advance
on a horizontal radius plus a vertical window; a stuck timer skips a point that a placed block or a
server push has made unreachable. Routes save to `keystrokes/repeatlb_route.json` through the
`Save route` / `Load route` buttons, and `Show path` draws the loop in the world.

### Packet-hold modules

`DelayKB`, `BackTrack`, `Freeze` and the existing `Blink` fake-lag mode all sit on one idea: buffer
packets, replay them in order, never drop or rewrite one. `DelayKB` delays the player's own
`C03PacketPlayer` stream, `BackTrack` and `Freeze` hold an opponent's inbound position packets. All
three keep-alive and transaction packets are exempt, because the server disconnects on a late keep
alive and a transaction that misses its window breaks containers. The buffer refuses rather than
drops once it is full, so a full queue degrades to "not lagging" instead of a permanent desync.

`EntityPacketDelay` is shared by `BackTrack` and `Freeze`, and its position estimate is rebuilt from
the queue rather than kept as a running sum. A rolling release hands back only the packets whose
deadline passed, so a sum that is zeroed on "anything was released" loses the deltas of every packet
still held; recomputing walks the held packets in arrival order, which also means a teleport in the
middle re-bases what follows it instead of being averaged with the deltas before it.

### LegitAura

`LegitAura` is the aura version of a triggerbot: the aim leads and the attack follows. Where
`AuraLB` fires as soon as a target is in range with the aim roughly on them, `LegitAura` sends
nothing until a deliberately narrow ray, cast down the angle actually being transmitted, lands on
the hitbox — with a randomised reaction delay between the crosshair arriving and the click. The
separation is the point: a crosshair that lands and fires in the same tick, every tick, is the most
obvious aura signature there is.

Every aim step is quantised to the granularity the player's own mouse sensitivity could produce
(`GCD`), and the flick mode accelerates in, eases out and stops short before correcting, because a
constant-speed sweep is the second most obvious one. The trigger ray is capped at vanilla's 3.0
blocks by default; `Extra reach` extends it by up to one more, off by default and starting at 0.2,
because the eye-to-hitbox distance is a value servers measure on every attack they receive. Swings
are skipped while the target's 1.8 hurt-immunity window is open, since the server discards those
hits anyway. W-tap, sprint reset and jump reset are key states and flags — no packets are
cancelled or fabricated.

### Nametags

`NametagsLB` keeps players on vanilla's `RenderLivingEvent.Specials.Pre` hook, which is the only
place a player's tag can be replaced in place. Mobs cannot use it: vanilla only asks for a nametag
when the entity already has a custom name, so an unnamed zombie never produces an event. Mobs are
therefore drawn from `Render3DEvent`, projecting each mob's head to screen space and drawing the text
in the 2D pass. The mob group has its own `Mobs` toggle, an optional `Named mobs only` filter, and a
separate `Mob range` (24 blocks by default) — on a mob-heavy server they outnumber players by an
order of magnitude and need their own budget. Armour stands are excluded because they are scenery.

### Visual-only modules

`SlowSwing` and `BHop` change nothing that leaves the client. `SlowSwing` stretches
`getArmSwingAnimationEnd()` through the `SwingAnimationEvent` hook, which is read by the first-person
renderer and by nothing else; the `C0APacketAnimation` sent to the server is untouched, so attack
rate is unchanged. `BHop` translates and rolls the model in `RenderPlayerEvent.Pre`, filtered to
`mc.thePlayer`, so motion, position and packets are all identical to vanilla.

### Info

`Info` reports the registry name of whatever the crosshair is on: blocks via
`Block.blockRegistry.getNameForObject` (`minecraft:diamond_ore`), dropped items via
`Item.getRegistryName()`, and entities via `EntityList.getEntityString` (`minecraft:Creeper` —
1.8 has no registry ids for entities, the class-string mapping is the id). The crosshair ray is cast
by the module rather than read from `mc.objectMouseOver`, so it keeps working with reach or rotation
modules active.

### `MurderMysteryV2`

TriggerBot's crosshair attack wrapped in a **2 → attack → 9** key sequence, for Murder Mystery.
Targets players only — the crosshair has to be on one, and it has to pass the reach, wall and
friend filters.

The three steps run across separate ticks via a small `Step` state machine (`WAITING` →
`AFTER_KEY_TWO` → `AFTER_ATTACK` → `WAITING`). Each delay slider is a real gate, so at 0 ms the
sequence still spans three ticks rather than collapsing into one input batch.

Once a sequence starts it **always runs to completion**, even if the crosshair leaves the target.
That matters: abandoning it halfway would leave the player holding slot 2 and never send 9.

Key presses go through `KeyBinding.setKeyBindState(key, true)` + `KeyBinding.onTick(key)` +
release — the same path a real keyboard event takes, so the binding's press time advances and
vanilla handles the held-slot change and its packet. It deliberately does **not** assign
`mc.thePlayer.inventory.currentItem`, which would move the slot without ever being a key press.

You are left on slot 9 after the sequence, which is what `Require empty hand` checks before firing.

### `BlockPvP`

On an uncancelled attack against a nearby opponent, `BlockPvP` makes a chance roll (20% by default;
wall checking is enabled by default). If selected, it uses a normal hotbar key press to switch from
sword slot 1 to a placeable block in slot 3, attempts exactly one supported block in the adjacent cell
toward that opponent, and returns to slot 1. It avoids interfering with Scaffold or SlotHandler and
skips blocked placements, missing items, friends, teammates, and anti-bot targets. Chance, cooldown,
target range, placement range, and both slot numbers are configurable.

### `BowAim`

BowAim aims the bow rather than the crosshair: the arrow drops after it leaves the bow, and the drop
grows with distance, so pointing straight at a target misses by more the further away it is. Instead
of that it searches for the pitch whose simulated flight actually passes through the target's
hitbox — coarse one-degree steps from 89° down to −29°, then a tenth-of-a-degree refine around the
closest miss — flying a virtual arrow with vanilla's `0.99` drag and `-0.05` gravity and testing the
whole movement segment so a fast arrow cannot tunnel through a narrow hitbox. The draw is scaled to
the same problem: a longer shot gets a longer draw between `Min charge` and `Max charge`, because a
weak arrow sags into the ground before it arrives. Movement is led by the estimated flight time, and
the shot is released only once the head is within `Release accuracy` degrees of the solution. `Target`
picks either the nearest valid enemy or whichever one the crosshair is already closest to.

With `Attack` enabled (the default), BowAim waits for the bow's actual charge time, then releases the
use key so vanilla fires the arrow. It accounts for the game's remaining-use-time counter, observes
the shot delay, and does not try to auto-fire without arrows unless in creative mode or using Infinity. Turn `Attack`
off for aim-only mode and manual firing. `RightSpamLB` stands down while BowAim manages a bow so its
clicks cannot cancel a charge.

`Preview` draws the arc that was solved, before the arrow is released. It is not a second
simulation: the same flight model the solver searches with is run once more with a vertex list
attached, so the line cannot describe a different shot from the one that will be taken, and it is
green when that arc ends inside the target's box and amber when nothing lands. `Trajectories` draws
the flight of whatever is held down the camera's angle; this draws the angle the module will
actually use, which on a fully solved long shot is well above where the bow is pointing.

### `AuraLB`

`AuraLB` is a visible-rotation, auto-attacking Killaura, distinct from the archived `LBAura`. It
selects players (or optionally mobs) by configurable FOV and a target
range capped at the normal 3-block survival reach, and supports friend, teammate, bot, invisibility,
and wall filters. The default aim point is upper chest, with neck and torso-center alternatives.
Rotation steps are sensitivity-quantised and applied to the player's visible view. Attacks use
unmodified vanilla crosshair hits and the measured hit point must remain within the configured reach
(maximum 3.0 blocks); no extended reach or fabricated entity hits are used. Auto-attacking is the
default; `Require attack key` is an optional manual-fire gate. CPS can be randomized, humanized, or
burst-patterned. Strafe modes include Circle, Left, Right, Adaptive, Zigzag, and Keep distance; they
redirect movement input without redirecting the visible aim. `Auto strafe` is optional, so by default
strafe runs while you provide movement input.

This uses normal game reach and attack handling; it is not an anti-cheat bypass or a guarantee of
compliance with any server's rules.

### `GigaLB`

`GigaLB` is block-clutch utility only; it does not attack entities. It can place while falling over
void, after a configurable fall distance, or predict an unsupported floor cell ahead and attempt a
clutch before you step off an edge. The pre-fall check has an adjustable lookahead. Placement range is
capped at the normal 4.5-block block-interaction range; search radius, rotation style/speed, delay,
automatic switching to placeable blocks, and swing visibility are configurable.

### `LBAura`

The LiquidBounce-style aura, kept **separate** from `KillAura` so the two can be compared. It does
not replace or wrap `KillAura` (955 lines, with blinking, autoblock and slot-restore behaviour).

What it does differently:

- Picks a target by **distance / lowest health / hurt time / yaw**.
- Computes the wanted angle, then walks toward it with `AimSimulator.rotMove` using the **GCD**
  correction, so the angle is one the mouse could physically have produced.
- `Jitter` randomises the aim point inside the hitbox instead of sitting dead centre.
- `GCD` and `Ray cast` can be switched off to compare the difference directly.
- Silent by default: rotations go onto `RotationEvent`, not `mc.thePlayer`. `Lock view` mode
  writes them to the player instead.
- Attacks go out through `Utils.attackEntity` exactly like a manual click. **No packet is
  cancelled and the hit result is never edited.**

`Ray cast: Strict` requires `rayCastStrict` to land on the exact target before committing to a
hit — a useful guard, at the cost of dropping hits that are geometrically valid.

### `ESP`

Draw style and colour rule are chosen **independently** via two `ModeValue` groups, so you get
4 × 4 combinations rather than one flattened list.

- Styles: `Box` (wireframe + optional fill), `2D` (screen-space rect from the eight projected
  bounding-box corners), `Legacy 2D` (two-rail silhouette), `Glow` (model re-rendered tinted).
- Colours: `Distance`, `Health`, `Static`, `Rainbow`.
- Overrides are checked **before** the colour mode and win over it: hurt → red, invisible →
  `Invisible` colour, friends → `Friends` colour. Setting the friend alpha to 0 disables that
  override without a separate toggle.

Limitations worth knowing: it iterates `playerEntities` only, so non-player living entities are
never drawn. `Glow` is a tinted `renderEntityStatic` call, not a shader silhouette.

### `VelocityLB` and `VelocityNew`

These are separate, mutually exclusive input helpers. Both wait for the local player's applied
`PostVelocityEvent`, use the matching `PreVelocityEvent` only to classify the impulse, and ignore
horizontal-zero fall-shaped impulses by default. Neither changes/cancels velocity packets, edits
`motionX`/`motionZ`, or uses a percentage chance or randomized reaction delay. Key pulses expire on
a client tick and restore the actual keyboard/mouse state.

- `VelocityLB` defaults to a one-tick vanilla jump-key pulse (`Jump reset`) on the post-hit hurt tick.
It also offers `Sneak tap` and `Jump + sneak`; it checks nearby opponents, movement/ground state,
liquids, and visibility.
- `VelocityNew` computes a counter direction from the received horizontal impulse and movement yaw,
then taps either the opposing strafe key or the strongest opposing movement key. It does not
turn the camera and, by default, only acts while the player already has a movement key held.

Using ordinary key inputs does not mean a server permits these assists; check that server's rules.

### `Phase`

Walks through solid blocks. 1.8.9 makes that awkward: `noClip` is a public field on `Entity` and
`moveEntity` honours it by moving the bounding box with no collision test at all, but
`EntityPlayer.onUpdate` opens with `this.noClip = this.isSpectator()` **every tick**, so a value set
once and forgotten is gone before movement is considered. The window that reset leaves open is the
one used here — `PreMoveEvent` is posted at the head of `moveEntityWithHeading`, which is after the
reset and upstream of the `moveEntity` call in every branch of that method, and `MoveEvent` wraps the
displacement itself. The flag is raised in both, and once more on `PreUpdateEvent` for the ticks where
no movement hook fires at all because the player is standing still inside a wall.

Nothing is teleported and no packet is rewritten: the client integrates with vanilla's own
collision-free path, so the position it sends is the position it has. `Gravity` is on by default
because `noClip` skips collision and nothing else — walking off a ledge still drops, and the void
still kills. Turning it off holds height instead, which is the one setting that turns this into a fly
module, so it is not the default.

`Vclip` is the fallback for servers where touching the movement path is not worth it: one vertical
teleport of `Clip distance` blocks per enable, rather than a repeated one, since repeating it every
tick would just be a vertical fly. It is honest about being visible in the packet stream — it is the
mode that does not depend on a tick-order assumption holding somewhere out of sight.

### `SprintLB`

Sprints by holding the sprint key, not by setting the sprint flag. The difference is the whole point:
`isSprinting()` is what `onUpdateWalkingPlayer` turns into a `START_SPRINTING` entity action, so
a module that forces the flag produces sprint behaviour no key press ever produced, and one that keeps
clearing it produces a stop/start pattern no hand produces either. `SprintLB` decides each tick whether
a player holding sprint would be sprinting — vanilla's own food, blindness and forward-input rules,
then its own ground/air/sneak/item switches — and holds the binding when they would. Vanilla's sprint
path then runs untouched, and the module writes no packets at all.

It re-asserts the press every tick because `ToggleSprint`, `WTap` and `VelocityLB` drive the same
binding, and it restores the real hardware state on release rather than a blanket false, so a manual
sprint survives the toggle. The settings (`While on ground`, `While in air`, `While sneaking`,
`While using item`, `Only while moving`) only decide when the key stays down; none of them force a
state vanilla has refused, because that is the pattern this module exists to avoid.

### `WTap`

Drops `W` for a few milliseconds after a hit and re-presses it, which re-sends the sprint state
and lines the next attack up with the knock-back bonus, then optionally flicks sideways. Modes:
`W tap`, `W + strafe`, `S tap`, `Combo`.

### `ArmorStandChams`

Draws armour stands through walls as a silhouette rather than a box. A box says where a hitbox is; a
stand on a lobby server is usually furniture — a shop hologram, a mannequin, decoration in spawn — so
what you actually want is the model itself, which is why this redraws each stand's own model with the
depth test off instead of outlining it.

The redraw goes through `RenderManager#getEntityRenderObject` rather than a private renderer field,
with the entity's interpolated position and the same rotate/scale matrix vanilla uses, so the
silhouette sits exactly on the stand and works with whatever `RenderArmorStand` the client has. A
stand whose renderer is missing is skipped instead of throwing out of the 3D pass. `Style` picks a
flat `Solid` fill or a traced `Outline`; `Opacity` and `Line width` only affect the one in use.
`Range` is 48 blocks by default, which is what keeps this cheap on a hub with dozens of stands.

`Show ghost stands` is off by default and exists because many servers hide holograms by spawning
invisible stands, which are still real entities. `Only behind walls` filters out stands that are
already visible if you want the silhouette purely as a wall-piercing cue. This is a render module: it
draws, it does not touch the entity, its hitbox, or anything sent to the server.

### `EspCorners` and `GeneratorESP`

Both draw in **world space** during `Render3DEvent` with the depth test off — the same approach
`MurderMystery` and `BedESP` use — so no matrix projection is involved. `EspCorners` strokes only
the four box corners. `GeneratorESP` walks a cylinder around you on a `Rate` timer and caches the
hits.

### `Freelook` vs `FreeLook`

Two distinct classes in two packages, and the split is forced by Windows: the filesystem is
case-insensitive, so `FreeLook.java` and `Freelook.java` could not coexist in one directory.
`Freelook` (render) shares the existing `orientCamera` injection with `FreeLook` (trash) rather
than adding a second hook, so only one drives the camera at a time. `Snaplook` is the part that
matters on strict servers — it pushes the camera angles onto the body so the server-tracked head
matches what is rendered.

---

## Dependencies

Three jars live in `libraries/` and are exploded into the output by the `embed` configuration:

| Jar | Why |
|---|---|
| `fastutil-core-8.5.14.jar` | primitive collections, used throughout entity and event handling |
| `json-20220924.jar` | config, profile and i18n serialisation |
| `discord-rpc.jar` | bundled, currently unreferenced by any source file |

Plus `commons-io`, Lombok `1.18.22`, `org.jetbrains:annotations`, and Forge/LWJGL on the Forge side.

**Lombok is compile-time only** — it is on the `compile` classpath via the buildscript, not the
runtime classpath. `@Getter`/`@Setter`/`@Data` annotations are not needed at runtime. But this
means **your IDE must have Lombok plugin enabled**, or `getSettings()`, `isEnabled()`,
`getX()` on events and dozens of other accessors will appear missing. If you see a wall of "cannot
find symbol: method getX()", enable the Lombok plugin before touching anything else.

`discord-rpc.jar` being unreferenced means it is dead weight in the output. Removing it is a
one-line `build.gradle` change plus the file — but check the CI workflow's Discord webhook step
first, since it posts build artifacts independently of this library.

---

## Known gotchas

**`Utils.nullCheck()` returns `true` when the player and world are *valid*.** The name reads
inverted and it is the cause of several modules silently doing nothing.

**Lombok is compile-time only.** Enable the IDE plugin or the API looks nonexistent.

**`ModeSetting.getInput()` returns a `double`.** Always `(int)` cast before indexing.

**Category comes from `super(...)`, not the comment.** The `//` block comments in
`ModuleManager.register()` are decoration only. The 2026 reorg sorted the old `legit` bucket into
real categories and moved everything else to `trash` — the search box still finds all of it.

**`ClickGui.onGuiClosed()` never fires.** Only `ModuleComponent.onGuiClosed()` does.

**API keys live in memory only.** `.chat gpt setkey` and `.setkey` hold keys in static fields for
the session. Nothing is written to disk or to this repo. Do not paste a key into source.

**The auto-updater is inert.** `AutoUpdate` parses a GitHub releases JSON from `Const.VERSION_URL`,
which is `""`, so the startup check and `.update` both fail harmlessly with
"Fail to check latest version." Set that constant to a real releases URL to enable it.

**`mcmod.info` describes upstream.** It lists `modid: keystrokes` and KeystrokesMod credits, while
`Client.java` declares `modid = "fullbright"`. Forge reads `Client.java`; `mcmod.info` is legacy.

**`ModuleManager.fastPlace` is declared but never assigned** — it is permanently `null`. Same for
several modules registered without a static field.

**Most modules are Hypixel-aware.** A large share of the speed, long-jump, scaffold and disabler
code branches on `Utils.isHypixel()`. Off Hypixel those fall back to a generic implementation or
no-op. That is expected, not a bug.

**The mixin manifest is the contract.** 50 client mixins and a build-time refmap. Adding a mixin
means three edits: the class, the manifest, and a refmap rebuild if it targets obfuscated names.

**`Const.NAME` is `"Cypher "` with a trailing space.** Intentional for concatenation, but it will
show up in naive string comparisons.

---

## Credits and licence

Forked from [KeystrokesMod](https://github.com/KeystrokesMod/KeystrokesMod) V5 by OFP, Fyu,
spiderfrog, Yario & Extazz, and qloha. Mixin work, the module additions documented here and the
build tooling are additions on top of that base.

GPL-3.0 — see [`LICENSE`](LICENSE). Upstream KeystrokesMod is © xia__mc.