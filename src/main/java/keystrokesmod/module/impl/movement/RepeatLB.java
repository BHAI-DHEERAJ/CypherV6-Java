package keystrokesmod.module.impl.movement;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import keystrokesmod.event.player.MoveInputEvent;
import keystrokesmod.event.render.Render3DEvent;
import keystrokesmod.event.world.WorldChangeEvent;
import keystrokesmod.eventbus.annotations.EventListener;
import keystrokesmod.module.Module;
import keystrokesmod.module.impl.player.Blink;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.module.setting.impl.SliderSetting;
import keystrokesmod.utility.Utils;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Records a route by walking it once, then walks it forever.
 *
 * <p>A waypoint is the player's position plus the inputs that were live on that tick: look
 * direction, jump, sneak, attack and use. Replay does not blind-fire those inputs back, because a
 * route recorded on a server with any latency would drift within seconds. Instead the replay steers
 * the camera at the next waypoint and presses forward, which re-derives the movement direction every
 * tick, while the recorded jump and sneak flags reproduce the parts of the path that forward cannot
 * infer.</p>
 *
 * <p>Movement is injected through {@link MoveInputEvent}, the same seam {@code Scaffold} and the
 * speed modules use. That is deliberate: it edits the input for the tick without touching the
 * physical key bindings, so nothing has to be restored when the module is turned off and the
 * player's own keys keep working.</p>
 *
 * <h3>Failure handling</h3>
 *
 * <ul>
 *     <li>Waypoints advance on a horizontal radius plus a vertical window, so a botched jump does
 *     not stall the route.</li>
 *     <li>A stuck timer skips a waypoint the player cannot reach — a block was placed in the path,
 *     the edge moved, the server pushed back.</li>
 *     <li>{@code Once} releases the inputs and stops; {@code Cycle} wraps to the start;
 *     {@code Ping-pong} walks the list backwards, which is the shape most grind routes want.</li>
 * </ul>
 */
public class RepeatLB extends Module {
    private static final int MODE_RECORD = 0;
    private static final int MODE_REPLAY = 1;

    private static final int LOOP_ONCE = 0;
    private static final int LOOP_CYCLE = 1;
    private static final int LOOP_PINGPONG = 2;

    private final ModeSetting mode;
    private final ModeSetting loop;
    private final SliderSetting sampleRate;
    private final SliderSetting advanceRadius;
    private final SliderSetting sprintDistance;
    private final SliderSetting stuckTimeout;
    private final ButtonSetting autoFace;
    private final ButtonSetting replayJump;
    private final ButtonSetting replaySneak;
    private final ButtonSetting replayClicks;
    private final ButtonSetting clearOnRecord;
    private final ButtonSetting showPath;
    private final ButtonSetting hudSize;

    private final List<Waypoint> route = new ArrayList<>();
    private final File file;

    private int tick;
    private int lastMode = -1;
    private int sampleCounter;
    private int index;
    private int direction = 1;
    private int stuckCounter;
    private int stuckGrace;
    private double lastX;
    private double lastZ;
    private boolean finished;

    /** The values handed to {@link MoveInputEvent} for the current tick. */
    private float replayForward;
    private float replayStrafe;
    private boolean replayJumpNow;
    private boolean replaySneakNow;

    /** True while this module is holding the sprint flag, so it can give it back. */
    private boolean forcedSprint;

    public RepeatLB() {
        super("RepeatLB", category.movement,
                "Records the route you walk, then repeats it forever: baritone-style waypoint loop.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Record", "Replay"}, MODE_RECORD,
                "Record samples your movement. Replay walks the stored route."));
        this.registerSetting(loop = new ModeSetting("Loop", new String[]{"Once", "Cycle", "Ping-pong"}, LOOP_CYCLE,
                "Once stops at the last point. Cycle jumps back to the start. Ping-pong walks it there" +
                        " and back, which is what most grind routes want."));
        this.registerSetting(sampleRate = new SliderSetting("Sample rate", 1, 1, 20, 1,
                "Ticks between recorded points. 1 is exact; higher values save memory on long routes."));
        this.registerSetting(advanceRadius = new SliderSetting("Advance radius", 0.7, 0.2, 2.0, 0.1,
                "How close you must be to a point before the route moves on, in blocks."));
        this.registerSetting(sprintDistance = new SliderSetting("Sprint distance", 4.0, 0.0, 12.0, 0.5,
                "Hold sprint when the next point is further than this."));
        this.registerSetting(stuckTimeout = new SliderSetting("Stuck timeout", 60, 20, 200, 10,
                "Ticks without progress before an unreachable point is skipped."));

        this.registerSetting(autoFace = new ButtonSetting("Auto face", true,
                "Steer the camera at the next point. Off uses the recorded look direction."));
        this.registerSetting(replayJump = new ButtonSetting("Replay jump", true,
                "Reproduce the recorded jump ticks, and jump automatically when the next point is higher."));
        this.registerSetting(replaySneak = new ButtonSetting("Replay sneak", true,
                "Reproduce the recorded sneak ticks, for edges and bridges."));
        this.registerSetting(replayClicks = new ButtonSetting("Replay clicks", true,
                "Reproduce left and right clicks recorded on the route."));
        this.registerSetting(clearOnRecord = new ButtonSetting("Clear on record", true,
                "Wipe the previous route when you switch to Record."));
        this.registerSetting(showPath = new ButtonSetting("Show path", true,
                "Draw boxes on the stored route in the world."));
        this.registerSetting(hudSize = new ButtonSetting("HUD size", true,
                "Show the point counter in the HUD entry."));

        this.registerSetting(new ButtonSetting("Clear route", this::clearRoute,
                "Erase every stored point."));
        this.registerSetting(new ButtonSetting("Save route", this::saveRoute,
                "Write the route to keystrokes/repeatlb_route.json."));
        this.registerSetting(new ButtonSetting("Load route", this::loadRoute,
                "Read the route back from disk."));

        this.file = new File(new File(mc.mcDataDir, "keystrokes"), "repeatlb_route.json");
        loadRouteQuietly();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        startRun();

        if (mode.getInput() == MODE_RECORD) {
            if (clearOnRecord.isToggled()) {
                route.clear();
            }
            Utils.sendMessage("&aRepeatLB recording" + (clearOnRecord.isToggled() ? " (cleared)" : " (appending)"));
        } else if (route.isEmpty()) {
            Utils.sendMessage("&cRepeatLB: no route. Record one first.");
        } else if (mc.thePlayer != null) {
            Utils.sendMessage("&aRepeatLB replaying " + route.size() + " points");
        }
    }

    /**
     * Puts every piece of run state back to the start of a fresh pass.
     *
     * <p>Called on enable and whenever the mode setting changes. Without the second case, switching
     * from Record to Replay mid-session left the index wherever recording had reach and the player
     * mid-route, so the first replay tick steered at a point far behind.</p>
     */
    private void startRun() {
        finished = false;
        index = 0;
        direction = 1;
        stuckCounter = 0;
        stuckGrace = 0;
        tick = 0;
        sampleCounter = 0;
        lastMode = (int) mode.getInput();
        clearReplayInputs();

        if (mc.thePlayer != null) {
            lastX = mc.thePlayer.posX;
            lastZ = mc.thePlayer.posZ;
        }
    }

    @Override
    public void onDisable() {
        clearReplayInputs();
    }

    @Override
    public String getInfo() {
        if (!hudSize.isToggled()) {
            return "";
        }
        if (mode.getInput() == MODE_RECORD) {
            return "REC " + route.size();
        }
        if (finished) {
            return "done";
        }
        return Math.min(index, route.size()) + "/" + route.size();
    }

    // ------------------------------------------------------------------ tick

    @Override
    public void onUpdate() {
        tick++;

        // The Mode setting can be flipped while the module stays enabled. Treat that as a new run
        // instead of inheriting an index from the other mode.
        if (lastMode != (int) mode.getInput()) {
            startRun();
        }

        if (!Utils.nullCheck()) {
            clearReplayInputs();
            return;
        }

        if (mode.getInput() == MODE_RECORD) {
            recordTick();
        } else {
            replayTick();
        }
    }

    private void recordTick() {
        if (sampleCounter++ % Math.max(1, (int) sampleRate.getInput()) != 0) {
            return;
        }

        route.add(new Waypoint(
                mc.thePlayer.posX,
                mc.thePlayer.posY,
                mc.thePlayer.posZ,
                mc.thePlayer.rotationYaw,
                mc.thePlayer.rotationPitch,
                mc.gameSettings.keyBindJump.isKeyDown(),
                mc.thePlayer.isSneaking() || mc.gameSettings.keyBindSneak.isKeyDown(),
                mc.gameSettings.keyBindAttack.isKeyDown(),
                mc.gameSettings.keyBindUseItem.isKeyDown()
        ));
    }

    private void replayTick() {
        if (route.isEmpty() || finished || mc.thePlayer.isDead || mc.currentScreen != null) {
            clearReplayInputs();
            return;
        }

        if (index < 0 || index >= route.size()) {
            if (!wrap()) {
                finish();
                return;
            }
        }

        Waypoint point = route.get(index);

        double dx = point.x - mc.thePlayer.posX;
        double dy = point.y - mc.thePlayer.posY;
        double dz = point.z - mc.thePlayer.posZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);

        // Reached this point: move to the next one before steering, so the tick that arrives and the
        // tick that leaves are never steering at a point already behind the player.
        if (horizontal <= advanceRadius.getInput() && Math.abs(dy) <= 1.6) {
            index += direction;

            if (index < 0 || index >= route.size()) {
                if (!wrap()) {
                    finish();
                    return;
                }
            }

            point = route.get(index);
            dx = point.x - mc.thePlayer.posX;
            dy = point.y - mc.thePlayer.posY;
            dz = point.z - mc.thePlayer.posZ;
            horizontal = Math.sqrt(dx * dx + dz * dz);
        }

        if (autoFace.isToggled()) {
            mc.thePlayer.rotationYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            mc.thePlayer.rotationPitch = point.pitch;
        } else {
            mc.thePlayer.rotationYaw = point.yaw;
            mc.thePlayer.rotationPitch = point.pitch;
        }

        replayForward = 1.0F;
        replayStrafe = 0.0F;

        replayJumpNow = replayJump.isToggled()
                && (point.jump || (dy > 0.6 && horizontal < 2.5 && mc.thePlayer.onGround));
        replaySneakNow = replaySneak.isToggled() && point.sneak;

        if (horizontal > sprintDistance.getInput() && !replaySneakNow) {
            mc.thePlayer.setSprinting(true);
            forcedSprint = true;
        }

        if (replayClicks.isToggled()) {
            Utils.sendClick(0, point.attack);
            Utils.sendClick(1, point.use);
        }

        checkStuck(horizontal);
    }

    /**
     * Skips a point the player has been unable to reach for too long.
     *
     * <p>Checked once every ten ticks rather than every tick: a single tick with zero movement is
     * ordinary (corner, jump apex, server push), while a second of no progress on a point still
     * ahead is a real block. Resetting the counter on any progress keeps a slow climb from being
     * mistaken for a stuck one.</p>
     */
    private void checkStuck(double horizontal) {
        if (++stuckGrace < 10) {
            return;
        }

        stuckGrace = 0;

        if (Math.hypot(mc.thePlayer.posX - lastX, mc.thePlayer.posZ - lastZ) < 0.05
                && horizontal > advanceRadius.getInput()) {
            if (++stuckCounter > stuckTimeout.getInput()) {
                stuckCounter = 0;
                index += direction;
                if (index < 0 || index >= route.size()) {
                    wrap();
                }
            }
        } else {
            stuckCounter = 0;
        }

        lastX = mc.thePlayer.posX;
        lastZ = mc.thePlayer.posZ;
    }

    /**
     * Moves past the end (or the start, walking backwards) according to the loop mode.
     *
     * @return false when the route is done and the caller should stop.
     */
    private boolean wrap() {
        final int selected = (int) loop.getInput();

        if (selected == LOOP_CYCLE) {
            index = 0;
            direction = 1;
            return !route.isEmpty();
        }

        if (selected == LOOP_PINGPONG) {
            if (index >= route.size()) {
                direction = -1;
                index = Math.max(0, route.size() - 2);
            } else if (index < 0) {
                direction = 1;
                index = Math.min(1, route.size() - 1);
            }
            return !route.isEmpty();
        }

        return false;
    }

    private void finish() {
        finished = true;
        clearReplayInputs();
    }

    // ------------------------------------------------------------------ input

    @EventListener
    public void onMoveInput(@NotNull MoveInputEvent event) {
        if (mode.getInput() != MODE_REPLAY || finished) {
            return;
        }

        event.setForward(replayForward);
        event.setStrafe(replayStrafe);
        event.setJump(replayJumpNow);
        event.setSneak(replaySneakNow);
    }

    private void clearReplayInputs() {
        replayForward = 0.0F;
        replayStrafe = 0.0F;
        replayJumpNow = false;
        replaySneakNow = false;

        // Replay is the only thing here that turns sprint on, and nothing was turning it back off:
        // finishing a route, or switching the module off mid-route, left the client sprinting with
        // no input behind it.
        if (forcedSprint) {
            forcedSprint = false;
            if (Utils.nullCheck() && mc.thePlayer.isSprinting()) {
                mc.thePlayer.setSprinting(false);
            }
        }
    }

    // ------------------------------------------------------------------ render

    @EventListener
    public void onRender3D(@NotNull Render3DEvent event) {
        if (!showPath.isToggled() || route.isEmpty()) {
            return;
        }

        final int step = Math.max(1, route.size() / 40);
        for (int i = 0; i < route.size(); i += step) {
            draw(route.get(i));
        }

        if (index >= 0 && index < route.size()) {
            draw(route.get(index));
        }
    }

    private void draw(Waypoint point) {
        Blink.drawBox(new Vec3(point.x, point.y, point.z));
    }

    // ------------------------------------------------------------------ storage

    private void clearRoute() {
        route.clear();
        index = 0;
        direction = 1;
        finished = false;
        Utils.sendMessage("&aRepeatLB route cleared");
    }

    private void saveRoute() {
        try {
            final JsonArray points = new JsonArray();

            for (Waypoint point : route) {
                final JsonObject json = new JsonObject();
                json.addProperty("x", point.x);
                json.addProperty("y", point.y);
                json.addProperty("z", point.z);
                json.addProperty("yaw", point.yaw);
                json.addProperty("pitch", point.pitch);
                json.addProperty("jump", point.jump);
                json.addProperty("sneak", point.sneak);
                json.addProperty("attack", point.attack);
                json.addProperty("use", point.use);
                points.add(json);
            }

            final JsonObject root = new JsonObject();
            root.add("points", points);

            final File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            try (FileWriter writer = new FileWriter(file)) {
                writer.write(root.toString());
            }

            Utils.sendMessage("&aRepeatLB saved " + route.size() + " points");
        } catch (Exception e) {
            Utils.sendMessage("&cRepeatLB save failed: " + e.getMessage());
        }
    }

    private void loadRoute() {
        final boolean loaded = loadRouteQuietly();
        Utils.sendMessage(loaded ? "&aRepeatLB loaded " + route.size() + " points" : "&cRepeatLB: no saved route");
    }

    private boolean loadRouteQuietly() {
        if (!file.exists()) {
            return false;
        }

        try (FileReader reader = new FileReader(file)) {
            final JsonObject root = new JsonParser().parse(reader).getAsJsonObject();
            final JsonArray points = root.getAsJsonArray("points");

            route.clear();
            for (JsonElement element : points) {
                final JsonObject json = element.getAsJsonObject();
                route.add(new Waypoint(
                        json.get("x").getAsDouble(),
                        json.get("y").getAsDouble(),
                        json.get("z").getAsDouble(),
                        json.get("yaw").getAsFloat(),
                        json.get("pitch").getAsFloat(),
                        json.get("jump").getAsBoolean(),
                        json.get("sneak").getAsBoolean(),
                        json.get("attack").getAsBoolean(),
                        json.get("use").getAsBoolean()
                ));
            }

            index = 0;
            direction = 1;
            finished = false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        index = 0;
        direction = 1;
        stuckCounter = 0;
        stuckGrace = 0;
        finished = false;
        clearReplayInputs();
    }

    /** One recorded tick: where the player was, where they looked, and what inputs were live. */
    private static final class Waypoint {
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;
        final boolean jump;
        final boolean sneak;
        final boolean attack;
        final boolean use;

        Waypoint(double x, double y, double z, float yaw, float pitch,
                 boolean jump, boolean sneak, boolean attack, boolean use) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.jump = jump;
            this.sneak = sneak;
            this.attack = attack;
            this.use = use;
        }
    }
}
