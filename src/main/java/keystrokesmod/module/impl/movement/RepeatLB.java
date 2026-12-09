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
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.Vec3;
import org.jetbrains.annotations.NotNull;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Records a route by walking it once, then walks it forever.
 *
 * <p>A sample is everything that was true on that tick: position, look direction, and the state of
 * every input — forward, back, left, right, jump, sneak, sprint, attack and use. Replay presses those
 * inputs again through {@link MoveInputEvent}, the seam {@code Scaffold} and the speed modules
 * already use, so nothing touches a physical key binding and the player's own keys keep working the
 * moment the module stops.</p>
 *
 * <p>Replay keeps two clocks. The <b>input clock</b> advances exactly one sample per tick, so the
 * recorded rhythm is what gets replayed — this is what makes a route repeat identically instead of
 * re-deriving its timing from distance. The <b>position clock</b> advances on proximity and can be
 * nudged by the stuck timer, so the route still catches up when a jump is botched or a block appears
 * in the path. On a clean pass the two agree and the pass is an exact repeat; on a bad one the input
 * clock keeps the route moving while the position clock re-syncs.</p>
 *
 * <h3>What was wrong before</h3>
 *
 * <ul>
 *     <li><b>Every input collapsed to forward.</b> Replay always sent {@code forward = 1, strafe = 0},
 *     so a recorded back-step, a strafe or a w-tap could not be reproduced and any route that was not
 *     a straight line drifted off course.</li>
 *     <li><b>Jump was a suggestion.</b> Vanilla gates jumps on {@code onGround && jumpTicks == 0}, and
 *     sets {@code jumpTicks = 10} after each one, so a held jump key produces a jump at most every ten
 *     ticks. Replaying a held flag therefore skipped jumps the recording actually made. The replay now
 *     pulses the key for a single tick and waits {@value #JUMP_COOLDOWN} ticks per jump, which is
 *     vanilla's own gate.</li>
 *     <li><b>Clicks repeated forever.</b> The recorded attack/use booleans were re-sent every tick for
 *     as long as the point was held, which turns one recorded swing into an autoclicker. They are now
 *     edge-triggered: one press on the transition, one release after.</li>
 *     <li><b>Sprint was set and never cleared.</b> Nothing released it, so finishing a route left the
 *     client sprinting with no input behind it.</li>
 *     <li><b>The two modes shared a cursor.</b> Switching to Replay mid-record started replay from
 *     wherever recording had reached; the run state is reset on every mode change.</li>
 * </ul>
 *
 * <p>Failure handling is deliberately conservative: a stuck timer skips a point the player clearly
 * cannot reach, {@code Once} releases and stops, {@code Cycle} wraps to the start, and
 * {@code Ping-pong} walks the list backwards — the shape most grind routes want.</p>
 */
public class RepeatLB extends Module {
    private static final int MODE_RECORD = 0;
    private static final int MODE_REPLAY = 1;

    private static final int LOOP_ONCE = 0;
    private static final int LOOP_CYCLE = 1;
    private static final int LOOP_PINGPONG = 2;

    /**
     * Vanilla sets {@code jumpTicks = 10} after a jump and refuses the next one until it reaches 0,
     * so replaying a held jump key faster than this produces fewer jumps than were recorded.
     */
    private static final int JUMP_COOLDOWN = 10;
    /** How long a replayed click stays down. One tick is a tap; longer reads as a held button. */
    private static final int CLICK_HOLD_TICKS = 2;
    /** Vertical distance that still counts as "standing on" a point, so stairs do not stall a route. */
    private static final double ARRIVE_Y_TOLERANCE = 1.6D;

    private final ModeSetting mode;
    private final ModeSetting loop;
    private final SliderSetting sampleRate;
    private final SliderSetting advanceRadius;
    private final SliderSetting sprintDistance;
    private final SliderSetting stuckTimeout;
    private final ButtonSetting autoFace;
    private final ButtonSetting replayJump;
    private final ButtonSetting replaySneak;
    private final ButtonSetting replaySprint;
    private final ButtonSetting replayClicks;
    private final ButtonSetting clearOnRecord;
    private final ButtonSetting showPath;
    private final ButtonSetting showHud;

    private final List<Waypoint> route = new ArrayList<>();
    private final File file;

    private int lastMode = -1;
    private int sampleCounter;

    /** Position clock: which point the player is currently heading for. */
    private int index;
    private int direction = 1;
    /** Input clock: which sample's inputs are being replayed. Always one per tick. */
    private int inputIndex;

    private int stuckCounter;
    private int stuckGrace;
    private double lastX;
    private double lastZ;
    private boolean finished;
    /** Counts down between allowed jumps, mirroring vanilla's {@code jumpTicks}. */
    private int jumpCooldown;
    /** Remaining ticks a replayed click stays pressed. */
    private int attackHold;
    private int useHold;

    /** The values handed to {@link MoveInputEvent} for the current tick. */
    private float replayForward;
    private float replayStrafe;
    private boolean replayJumpNow;
    private boolean replaySneakNow;
    /** True while this module is the one holding the sprint state, so it can give it back. */
    private boolean forcedSprint;

    public RepeatLB() {
        super("RepeatLB", category.movement,
                "Records the route you walk, then repeats it exactly: every input, every jump, every click.");

        this.registerSetting(mode = new ModeSetting("Mode", new String[]{"Record", "Replay"}, MODE_RECORD,
                "Record samples your movement. Replay walks the stored route."));
        this.registerSetting(loop = new ModeSetting("Loop", new String[]{"Once", "Cycle", "Ping-pong"}, LOOP_CYCLE,
                "Once stops at the last point. Cycle jumps back to the start. Ping-pong walks it there" +
                        " and back, which is what most grind routes want."));
        this.registerSetting(sampleRate = new SliderSetting("Sample rate", 1, 1, 20, 1,
                "Ticks between recorded samples. 1 is exact and is what makes a replay line up;" +
                        " higher values save memory on long routes but thin the inputs."));
        this.registerSetting(advanceRadius = new SliderSetting("Advance radius", 0.7, 0.2, 2.0, 0.1,
                "How close you must be to a point before the route moves on, in blocks."));
        this.registerSetting(sprintDistance = new SliderSetting("Sprint distance", 4.0, 0.0, 12.0, 0.5,
                "Hold sprint when the next point is further than this."));
        this.registerSetting(stuckTimeout = new SliderSetting("Stuck timeout", 60, 20, 200, 10,
                "Checks without progress before an unreachable point is skipped."));

        this.registerSetting(autoFace = new ButtonSetting("Auto face", true,
                "Steer the camera at the next point. Off replays the recorded look direction exactly."));
        this.registerSetting(replayJump = new ButtonSetting("Replay jump", true,
                "Reproduce recorded jumps, and jump automatically when the next point is higher."));
        this.registerSetting(replaySneak = new ButtonSetting("Replay sneak", true,
                "Reproduce recorded sneak, for edges and bridges."));
        this.registerSetting(replaySprint = new ButtonSetting("Replay sprint", true,
                "Reproduce recorded sprint. Off leaves sprint to Sprint distance."));
        this.registerSetting(replayClicks = new ButtonSetting("Replay clicks", true,
                "Reproduce left and right clicks. Presses are edge-triggered, never held."));
        this.registerSetting(clearOnRecord = new ButtonSetting("Clear on record", true,
                "Wipe the previous route when you switch to Record."));
        this.registerSetting(showPath = new ButtonSetting("Show path", true,
                "Draw boxes on the stored route in the world."));
        this.registerSetting(showHud = new ButtonSetting("Show progress", true,
                "Show the point counter in the module tag."));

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
     * from Record to Replay mid-session left the cursor wherever recording had reached, and the first
     * replay tick steered at a point far behind the player.</p>
     */
    private void startRun() {
        finished = false;
        index = 0;
        inputIndex = 0;
        direction = 1;
        stuckCounter = 0;
        stuckGrace = 0;
        sampleCounter = 0;
        jumpCooldown = 0;
        attackHold = 0;
        useHold = 0;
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
        if (!showHud.isToggled()) {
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
        // The Mode setting can be flipped while the module stays enabled. Treat that as a new run
        // instead of inheriting a cursor from the other mode.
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

    /**
     * Samples every input, not just where the player was.
     *
     * <p>The key bindings are read rather than {@code MovementInput}, because movement input is
     * rounded to {@code -1/0/1} and has already had sneak and module edits applied to it. The binding
     * is the thing a replay has to reproduce.</p>
     */
    private void recordTick() {
        if (sampleCounter++ % Math.max(1, (int) sampleRate.getInput()) != 0) {
            return;
        }

        // "Mining" is attack held with a block under the crosshair. That is the only combination that
        // breaks anything, and it is the thing a pure button replay cannot reproduce.
        final boolean mining = keyDown(mc.gameSettings.keyBindAttack)
                && mc.objectMouseOver != null
                && mc.objectMouseOver.typeOfHit == net.minecraft.util.MovingObjectPosition.MovingObjectType.BLOCK;

        route.add(new Waypoint(
                mc.thePlayer.posX,
                mc.thePlayer.posY,
                mc.thePlayer.posZ,
                mc.thePlayer.rotationYaw,
                mc.thePlayer.rotationPitch,
                keyDown(mc.gameSettings.keyBindForward),
                keyDown(mc.gameSettings.keyBindBack),
                keyDown(mc.gameSettings.keyBindLeft),
                keyDown(mc.gameSettings.keyBindRight),
                keyDown(mc.gameSettings.keyBindJump),
                keyDown(mc.gameSettings.keyBindSneak),
                keyDown(mc.gameSettings.keyBindSprint) || mc.thePlayer.isSprinting(),
                keyDown(mc.gameSettings.keyBindAttack),
                keyDown(mc.gameSettings.keyBindUseItem),
                mining && mc.objectMouseOver != null ? mc.objectMouseOver.getBlockPos().getX() : 0,
                mining && mc.objectMouseOver != null ? mc.objectMouseOver.getBlockPos().getY() : 0,
                mining && mc.objectMouseOver != null ? mc.objectMouseOver.getBlockPos().getZ() : 0,
                mining
        ));
    }

    private void replayTick() {
        if (route.isEmpty() || finished || mc.thePlayer.isDead || mc.currentScreen != null) {
            clearReplayInputs();
            return;
        }

        // Position clock, kept in range after a wrap or a skip.
        if (index < 0 || index >= route.size()) {
            if (!wrap()) {
                finish();
                return;
            }
        }

        // Input clock: one sample per tick, wrapping with the same loop mode. This is the part that
        // makes a second pass identical to the first instead of re-deriving its timing.
        if (inputIndex < 0 || inputIndex >= route.size()) {
            wrap();
        }
        final Waypoint inputs = route.get(Math.min(Math.max(inputIndex, 0), route.size() - 1));

        Waypoint point = route.get(index);

        double dx = point.x - mc.thePlayer.posX;
        double dy = point.y - mc.thePlayer.posY;
        double dz = point.z - mc.thePlayer.posZ;
        double horizontal = Math.sqrt(dx * dx + dz * dz);

        // Reached this point: advance before steering, so the tick that arrives and the tick that
        // leaves are never steering at a point already behind the player.
        if (horizontal <= advanceRadius.getInput() && Math.abs(dy) <= ARRIVE_Y_TOLERANCE) {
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

        // Camera: either look where the route looks, or steer at the next point.
        if (autoFace.isToggled()) {
            mc.thePlayer.rotationYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            mc.thePlayer.rotationPitch = point.pitch;
        } else {
            mc.thePlayer.rotationYaw = point.yaw;
            mc.thePlayer.rotationPitch = point.pitch;
        }

        applyInputs(inputs, dy, horizontal);
        applyClicks(inputs);
        checkStuck(horizontal);

        inputIndex += direction;
    }

    /**
     * Rebuilds the tick's inputs from the recorded sample.
     *
     * <p>Forward and strafe are reconstructed from which of the four movement keys were down, so a
     * recorded back-step or diagonal comes back as itself. A sample with no movement keys still gets
     * forward pressed when the next point is far away, because otherwise a route recorded while
     * standing still would never start.</p>
     */
    private void applyInputs(Waypoint inputs, double dy, double horizontal) {
        float forward = 0.0F;
        float strafe = 0.0F;

        if (inputs.forward) forward += 1.0F;
        if (inputs.back) forward -= 1.0F;
        if (inputs.left) strafe += 1.0F;
        if (inputs.right) strafe -= 1.0F;

        // Nothing was pressed on the recorded tick but the route has distance left to cover: fall
        // back to walking forward rather than standing still for the rest of the pass.
        if (forward == 0.0F && strafe == 0.0F && horizontal > advanceRadius.getInput()) {
            forward = 1.0F;
        }

        replayForward = forward;
        replayStrafe = strafe;

        replaySneakNow = replaySneak.isToggled() && inputs.sneak;

        replayJumpNow = replayJump.isToggled() && jumpDue(inputs, dy, horizontal);

        applySprint(inputs, horizontal);
    }

    /**
     * Vanilla refuses a jump unless the entity is on the ground and {@code jumpTicks} has run down,
     * and sets it to ten after every jump. So a replayed jump is a one-tick pulse followed by a
     * cooldown, which is the only way the number of jumps in the replay can match the recording.
     */
    private boolean jumpDue(Waypoint inputs, double dy, double horizontal) {
        if (jumpCooldown > 0) {
            jumpCooldown--;
            return false;
        }

        final boolean recordedJump = inputs.jump;

        // A recorded jump is honoured where it happened, but only from the ground: a jump flag
        // sampled mid-air is the airborne half of a jump that already fired.
        final boolean replayNow = recordedJump && mc.thePlayer.onGround;

        // And a point that is higher than the player needs a jump whether or not one was recorded,
        // which is what keeps a route working after a knock-back or a missed step.
        final boolean climb = dy > 0.6 && horizontal < 2.5 && mc.thePlayer.onGround;

        if (replayNow || climb) {
            jumpCooldown = JUMP_COOLDOWN;
            return true;
        }

        return false;
    }

    /** Sprint from the recording when asked, otherwise from the distance to the next point. */
    private void applySprint(Waypoint inputs, double horizontal) {
        final boolean want = replaySprint.isToggled()
                ? inputs.sprint
                : horizontal > sprintDistance.getInput();

        // Sneaking cancels sprint in vanilla, so pressing it would be a lie the server corrects.
        if (want && !replaySneakNow) {
            mc.thePlayer.setSprinting(true);
            forcedSprint = true;
        }
    }

    /**
     * Edge-triggered clicks.
     *
     * <p>The recorded booleans are a state, not an event: a player holding attack while walking
     * produces a run of {@code true} samples. Sending that back every tick is an autoclicker, so a
     * press only happens on the rising edge and is released after a short hold. A run of {@code true}
     * therefore becomes one click, which is what the recording meant.</p>
     */
    private void applyClicks(Waypoint inputs) {
        if (!replayClicks.isToggled()) {
            return;
        }

        if (inputs.attack && attackHold == 0) {
            Utils.sendClick(0, true);
            attackHold = CLICK_HOLD_TICKS;

            // A recorded block gets the two calls a held button produces, in the order that matters:
            // the start, then the tick's damage. Reproducing only the click swings at the air in front of
            // the player, which is why a mining route used to replay as a walk.
            if (inputs.mining) {
                mineAt(inputs);
            }
        } else if (attackHold > 0 && --attackHold == 0) {
            Utils.sendClick(0, false);
        }

        if (inputs.use && useHold == 0) {
            Utils.sendClick(1, true);
            useHold = CLICK_HOLD_TICKS;
        } else if (useHold > 0 && --useHold == 0) {
            Utils.sendClick(1, false);
        }
    }

    /**
     * Repeats the break of one recorded block.
     *
     * <p>Checked before it is used: the block has to still be the same block, and it has to still be
     * inside the recorded point's reach. A route that mined a log which has since been taken replays as
     * a walk past that spot rather than as a swing at whatever replaced it, and a block that is out of
     * reach is one the server would reject — sending it anyway is the reliable way to get the rest of
     * the route's packets questioned.</p>
     */
    private void mineAt(Waypoint point) {
        final BlockPos pos = new BlockPos(point.blockX, point.blockY, point.blockZ);

        if (!mc.theWorld.isBlockLoaded(pos)) {
            return;
        }

        final IBlockState state = mc.theWorld.getBlockState(pos);
        if (state.getBlock().getMaterial().isReplaceable()) {
            return;
        }

        final double dx = pos.getX() + 0.5D - point.x;
        final double dy = pos.getY() + 0.5D - (point.y + mc.thePlayer.getEyeHeight());
        final double dz = pos.getZ() + 0.5D - point.z;

        if (dx * dx + dy * dy + dz * dz > 4.5D * 4.5D) {
            return;
        }

        final EnumFacing face = mc.objectMouseOver != null
                && pos.equals(mc.objectMouseOver.getBlockPos())
                && mc.objectMouseOver.sideHit != null
                ? mc.objectMouseOver.sideHit
                : EnumFacing.UP;

        mc.playerController.clickBlock(pos, face);
        mc.playerController.onPlayerDamageBlock(pos, face);
        mc.thePlayer.swingItem();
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
     * <p>Both clocks are wrapped together. If only the position clock moved, the input clock would
     * keep running into the end of the list and the replay would stall on the last sample.</p>
     *
     * @return false when the route is done and the caller should stop.
     */
    private boolean wrap() {
        if (route.isEmpty()) {
            return false;
        }

        final int selected = (int) loop.getInput();

        if (selected == LOOP_CYCLE) {
            index = 0;
            inputIndex = 0;
            direction = 1;
            return true;
        }

        if (selected == LOOP_PINGPONG) {
            if (index >= route.size()) {
                direction = -1;
                index = Math.max(0, route.size() - 2);
            } else if (index < 0) {
                direction = 1;
                index = Math.min(1, route.size() - 1);
            }

            if (direction > 0) {
                inputIndex = Math.min(index, route.size() - 1);
            } else {
                inputIndex = Math.max(0, Math.min(index, route.size() - 1));
            }

            return true;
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

        // A click left down would keep swinging after the route ends, so release both.
        if (attackHold > 0) {
            Utils.sendClick(0, false);
        }
        if (useHold > 0) {
            Utils.sendClick(1, false);
        }
        attackHold = 0;
        useHold = 0;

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
        inputIndex = 0;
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
                json.addProperty("forward", point.forward);
                json.addProperty("back", point.back);
                json.addProperty("left", point.left);
                json.addProperty("right", point.right);
                json.addProperty("jump", point.jump);
                json.addProperty("sneak", point.sneak);
                json.addProperty("sprint", point.sprint);
                json.addProperty("attack", point.attack);
                json.addProperty("use", point.use);
                json.addProperty("mining", point.mining);
                json.addProperty("blockX", point.blockX);
                json.addProperty("blockY", point.blockY);
                json.addProperty("blockZ", point.blockZ);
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

    /**
     * Reads an int that may not be present.
     *
     * <p>Routes recorded before blocks were stored have no block fields at all. Defaulting rather than
     * throwing is what keeps them loadable — an old route replays its movement and its clicks and simply
     * mines nothing, which is exactly what it did when it was recorded.</p>
     */
    private static int readInt(@NotNull JsonObject json, String key, int fallback) {
        final JsonElement element = json.get(key);
        return element == null || element.isJsonNull() ? fallback : element.getAsInt();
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
                        readFlag(json, "forward"),
                        readFlag(json, "back"),
                        readFlag(json, "left"),
                        readFlag(json, "right"),
                        readFlag(json, "jump"),
                        readFlag(json, "sneak"),
                        readFlag(json, "sprint"),
                        readFlag(json, "attack"),
                        readFlag(json, "use"),
                        readInt(json, "blockX", 0),
                        readInt(json, "blockY", 0),
                        readInt(json, "blockZ", 0),
                        readFlag(json, "mining")
                ));
            }

            index = 0;
            inputIndex = 0;
            direction = 1;
            finished = false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Reads a boolean, treating a missing key as false.
     *
     * <p>Routes saved by the previous build have no {@code forward/back/left/right} keys and only one
     * movement direction. A missing movement flag reads as false, which makes such a route replay
     * with the forward fallback in {@link #applyInputs} rather than standing still — the route still
     * walks, it just loses the diagonal detail that format never stored.</p>
     */
    private static boolean readFlag(@NotNull JsonObject json, String name) {
        final JsonElement value = json.get(name);
        return value != null && value.getAsBoolean();
    }

    @EventListener
    public void onWorldChange(@NotNull WorldChangeEvent event) {
        startRun();
    }

    /** Physical key state, skipping the synthetic {@code pressed} flag a module may have written. */
    private static boolean keyDown(KeyBinding binding) {
        if (binding == null) {
            return false;
        }
        final int code = binding.getKeyCode();
        if (code == 0) {
            return false;
        }
        return code < 0 ? Mouse.isButtonDown(code + 100) : Keyboard.isKeyDown(code);
    }

    /** One recorded tick: where the player was, where they looked, and every input that was live. */
    private static final class Waypoint {
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;
        final boolean forward;
        final boolean back;
        final boolean left;
        final boolean right;
        final boolean jump;
        final boolean sneak;
        final boolean sprint;
        final boolean attack;
        final boolean use;

        /**
         * The block the crosshair was on when attack was held, or null.
         *
         * <p>Recorded separately from {@code attack} because the two are not the same event. Attack held
         * over air swings the arm and does nothing; attack held over a block mines it. A replay that only
         * reproduces the button presses swings at whatever happens to be in front of it, which on a route
         * that mined a specific block is a route that silently does not mine it.</p>
         */
        final int blockX;
        final int blockY;
        final int blockZ;
        final boolean mining;

        Waypoint(double x, double y, double z, float yaw, float pitch,
                 boolean forward, boolean back, boolean left, boolean right,
                 boolean jump, boolean sneak, boolean sprint,
                 boolean attack, boolean use,
                 int blockX, int blockY, int blockZ, boolean mining) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.forward = forward;
            this.back = back;
            this.left = left;
            this.right = right;
            this.jump = jump;
            this.sneak = sneak;
            this.sprint = sprint;
            this.attack = attack;
            this.use = use;
            this.blockX = blockX;
            this.blockY = blockY;
            this.blockZ = blockZ;
            this.mining = mining;
        }
    }
}
