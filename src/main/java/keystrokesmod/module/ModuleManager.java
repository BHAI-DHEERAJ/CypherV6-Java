package keystrokesmod.module;

import keystrokesmod.module.impl.client.*;
import keystrokesmod.module.impl.combat.*;
import keystrokesmod.module.impl.exploit.*;
import keystrokesmod.module.impl.fun.*;
import keystrokesmod.module.impl.legit.*;
import keystrokesmod.module.impl.minigames.*;
import keystrokesmod.module.impl.movement.*;
import keystrokesmod.module.impl.other.*;
import keystrokesmod.module.impl.player.*;
import keystrokesmod.module.impl.render.*;
import keystrokesmod.module.impl.smp.*;
import keystrokesmod.module.impl.world.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class ModuleManager {
    public static List<Module> organizedModules = new ArrayList<>();
    public static Module longJump;
    public static Blink blink;
    public static Module fastPlace;
    public static MurderMystery murderMystery;
    public static BedAura bedAura;
    public static Module commandLine;
    public static Module antiBot;
    public static NoSlow noSlow;
    public static KillAura killAura;
    public static AuraLB auraLB;
    public static SprintLB sprintLB;
    public static ArmorStandChams armorStandChams;
    public static Phase phase;
    public static RepeatLB repeatLB;
    public static DelayKB delayKB;
    public static KnockbackDelay knockbackDelay;
    public static BackTrack backTrack;
    public static Freeze freeze;
    public static TriggerBot triggerBot;
    public static LegitAura legitAura;
    public static KBDisplacement kbDisplacement;
    public static FakePlayer fakePlayer;
    public static BedDefenderLB bedDefenderLB;
    public static BlockPvP blockPvP;
    public static AutoClicker autoClicker;
    public static HitBox hitBox;
    public static Reach reach;
    public static HUD hud;
    public static Fly fly;
    public static Potions potions;
    public static PlayerESP playerESP;
    public static KeepSprint keepSprint;
    public static Tower tower;
    public static Speed speed;
    public static Scaffold scaffold;
    public static TargetStrafe targetStrafe;
    public static HitSelect hitSelect;
    public static HitFlick hitFlick;
    public static NoHurtCam noHurtCam;
    public static NoCameraClip noCameraClip;
    public static CustomName customName;
    public static CustomFOV customFOV;
    public static NoBackground noBackground;
    public static Particles particles;
    public static RecordClick recordClick;
    public static FreeLook freeLook;
    public static Freelook freelook;
    public static ChestStealer chestStealer;
    public static Sprint sprint;
    public static RotationHandler rotationHandler;
    public static CustomCape customCape;
    public static ClientSpoofer clientSpoofer;
    public static ModSpoofer modSpoofer;
    public static SlotHandler slotHandler;
    public static Watermark watermark;
    public static Notifications notifications;
    public static ExploitFixer exploitFixer;
    public static RageBot rageBot;
    public static TargetHUD targetHUD;
    public static Language language;
    public static ClientTheme clientTheme;
    public static ViaVersionFix viaVersionFix;
    public static HudChat hudChat;
    public static HudLB hudLB;
    public static SwingModel swingModel;
    public static ChatAI chatAI;
    public static ModuleNotification moduleNotification;
    public static Optimize optimize;
    public static ToggleSprint toggleSprint;
    public static CommandChat commandChat;
    public static Disabler disabler;
    public static HitLog hitLog;
    public static InvMove invMove;
    public static SafeWalk safeWalk;
    public static BedWars bedwars;
    public static BedESP bedESP;
    public static ItemPhysics itemPhysics;
    public static FakeLag fakeLag;
    public static SlowSwing slowSwing;
    public static Info info;
    public static BHop bHop;
    public static AutoParkour autoParkour;
    public static Derp derp;

    static List<Module> modules = new ArrayList<>();

    public void register() {
        // client
        this.addModule(commandChat = new CommandChat());
        this.addModule(commandLine = new CommandLine());
        this.addModule(new Gui());
        this.addModule(new Settings());
        this.addModule(notifications = new Notifications());
        this.addModule(language = new Language());
        this.addModule(optimize = new Optimize());

        // combat
        this.addModule(hitLog = new HitLog());
        this.addModule(autoClicker = new AutoClicker());
        this.addModule(hitBox = new HitBox());
        this.addModule(hitSelect = new HitSelect());
        this.addModule(hitFlick = new HitFlick());
        this.addModule(killAura = new KillAura());
        this.addModule(new LBAura());
        this.addModule(legitAura = new LegitAura());
        this.addModule(kbDisplacement = new KBDisplacement());
        this.addModule(fakePlayer = new FakePlayer());
        this.addModule(rageBot = new RageBot());
        this.addModule(reach = new Reach());

        // render (poses the player model; registered with the other visual modules)
        this.addModule(derp = new Derp());

        // fun

        // minigames
        this.addModule(bedwars = new BedWars());
        this.addModule(new DuelsStats());

        // movement
        this.addModule(autoParkour = new AutoParkour());
        this.addModule(invMove = new InvMove());
        this.addModule(bHop = new BHop());
        this.addModule(fly = new Fly());
        this.addModule(keepSprint = new KeepSprint());
        this.addModule(longJump = new LongJump());
        this.addModule(noSlow = new NoSlow());
        this.addModule(speed = new Speed());
        this.addModule(sprint = new Sprint());
        this.addModule(targetStrafe = new TargetStrafe());

        // other
        this.addModule(recordClick = new RecordClick());
        this.addModule(rotationHandler = new RotationHandler());
        this.addModule(slotHandler = new SlotHandler());
        this.addModule(hudChat = new HudChat());
        // On by default: the point of the module is to replace the vanilla log, which leaves the
        // reply unusable if it starts off and nobody finds it.
        hudChat.enable();
        this.addModule(chatAI = new ChatAI());

        // player
        this.addModule(blink = new Blink());
        this.addModule(chestStealer = new ChestStealer());
        this.addModule(new Freecam());
        this.addModule(fakeLag = new FakeLag());

        // render
        this.addModule(new ESP());
        this.addModule(new EntityESP());
        this.addModule(new ItemESP());
        this.addModule(bedESP = new BedESP());
        this.addModule(customCape = new CustomCape());
        this.addModule(customName = new CustomName());
        this.addModule(customFOV = new CustomFOV());
        this.addModule(freeLook = new FreeLook());
        this.addModule(freelook = new Freelook());
        this.addModule(hud = new HUD());
        this.addModule(noBackground = new NoBackground());
        this.addModule(noCameraClip = new NoCameraClip());
        this.addModule(noHurtCam = new NoHurtCam());
        this.addModule(particles = new Particles());
        this.addModule(playerESP = new PlayerESP());
        this.addModule(potions = new Potions());
        this.addModule(targetHUD = new TargetHUD());
        this.addModule(hudLB = new HudLB());
        this.addModule(new Animator());
        this.addModule(swingModel = new SwingModel());
        this.addModule(new Trajectories());
        this.addModule(watermark = new Watermark());
        this.addModule(new KillMessage());
        this.addModule(clientTheme = new ClientTheme());

        // world
        this.addModule(safeWalk = new SafeWalk());
        this.addModule(antiBot = new AntiBot());
        this.addModule(bedAura = new BedAura());
        this.addModule(scaffold = new Scaffold());
        this.addModule(tower = new Tower());
        this.addModule(new AutoTower());

        // smp: mechanics that only exist on a server newer than the client
        this.addModule(new SMPTriggerBot());
        this.addModule(new AutoSugarcane());
        this.addModule(new AutoFarm());
        this.addModule(new AutoNuker());
        this.addModule(new AutoLog());
        this.addModule(new AutoSell());
        this.addModule(new AutoFish());
        this.addModule(new AutoArmor());
        this.addModule(new AutoPot());
        this.addModule(new AutoEat());
        this.addModule(new AutoTool());
        this.addModule(new AutoSword());
        this.addModule(new AutoTotem());
        this.addModule(new AutoRespawn());
        this.addModule(new AutoRejoin());

        // legit
        this.addModule(bedDefenderLB = new BedDefenderLB());
        this.addModule(blockPvP = new BlockPvP());
        this.addModule(auraLB = new AuraLB());
        this.addModule(new BowAim());
        this.addModule(triggerBot = new TriggerBot());
        this.addModule(new RightSpamLB());
        this.addModule(new BedBreakerLB());
        this.addModule(new AimAssist());
        this.addModule(new BlockESP());
        this.addModule(new VelocityLB());
        this.addModule(new VelocityNew());
        this.addModule(new WTap());
        this.addModule(delayKB = new DelayKB());
        this.addModule(knockbackDelay = new KnockbackDelay());
        this.addModule(backTrack = new BackTrack());
        this.addModule(freeze = new Freeze());
        this.addModule(murderMystery = new MurderMystery());
        this.addModule(new FreecamLB());
        this.addModule(new SafewalkLB());
        this.addModule(new CoverWall());
        this.addModule(new EspCorners());
        this.addModule(new GeneratorESP());
        this.addModule(new AutoMine());
        this.addModule(new GigaLB());
        this.addModule(new MurderMysteryV2());
        this.addModule(new TracersLB());
        this.addModule(new NametagsLB());
        this.addModule(toggleSprint = new ToggleSprint());
        this.addModule(sprintLB = new SprintLB());
        this.addModule(armorStandChams = new ArmorStandChams());
        this.addModule(phase = new Phase());
        this.addModule(repeatLB = new RepeatLB());
        this.addModule(itemPhysics = new ItemPhysics());
        this.addModule(moduleNotification = new ModuleNotification());
        this.addModule(slowSwing = new SlowSwing());
        this.addModule(info = new Info());

        // exploit
        this.addModule(disabler = new Disabler());
        this.addModule(clientSpoofer = new ClientSpoofer());
        this.addModule(modSpoofer = new ModSpoofer());
        this.addModule(exploitFixer = new ExploitFixer());
        this.addModule(viaVersionFix = new ViaVersionFix());

        // enable
        antiBot.enable();
        commandChat.enable();
        clientTheme.enable();
        optimize.enable();
        modules.sort(Comparator.comparing(Module::getPrettyName));
    }

    public void addModule(Module m) {
        modules.add(m);
    }

    /** Static view of every registered module, for callers without a manager instance. */
    public static List<Module> allModules() {
        return modules;
    }

    public List<Module> getModules() {
        return modules;
    }

    public List<Module> inCategory(Module.category category) {
        ArrayList<Module> categoryML = new ArrayList<>();

        for (Module mod : this.getModules()) {
            if (mod.moduleCategory().equals(category)) {
                categoryML.add(mod);
            }
        }

        return categoryML;
    }

    public Module getModule(String moduleName) {
        for (Module module : modules) {
            if (module.getName().equals(moduleName)) {
                return module;
            }
        }
        return null;
    }
}
