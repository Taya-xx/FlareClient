package mindustry.core;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.math.Mathf;
import arc.math.Rand;
import arc.scene.style.BaseDrawable;
import arc.scene.style.NinePatchDrawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.ImageButton.ImageButtonStyle;
import arc.scene.ui.Label;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.StringMap;
import arc.util.Align;
import arc.util.TaskQueue;
import arc.util.Time;
import mindustry.game.EventType.ResetEvent;
import mindustry.game.EventType.WorldLoadEvent;
import mindustry.game.FlareInvasionWorker;
import mindustry.game.FlareInvasions;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.FlarePresentation;
import mindustry.graphics.LauncherMods;
import mindustry.graphics.Pal;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import static mindustry.Vars.*;

/** Runs complete 60 Hz world updates on a clock independent of presentation frames. */
public final class FlareTime{
    private static final double ticksPerSecond = 60.0;
    private static final int minLevel = -8, maxLevel = 8;
    private static final long frameBudget = 10_000_000L;
    private static final double backlogLimit = 256.0;
    private static final TaskQueue worldTasks = new TaskQueue();
    private static final Rand worldRandom = new Rand();
    private static final String randomA = "flare-clock-random-a", randomB = "flare-clock-random-b";
    private static long frameStart = Long.MIN_VALUE;
    private static double pending;
    private static float frameInterpolation;
    private static int level, worldGeneration, frameTicks;
    private static boolean restoredRandom;

    private FlareTime(){}

    public static void install(){
        mindustry.world.blocks.defense.turrets.FlareTurretShots.install();
        Events.on(ResetEvent.class, event -> {
            restoredRandom = false;
            reset();
        });
        Events.on(WorldLoadEvent.class, event -> {
            reset();
            if(worldClock()){
                if(!restoredRandom) worldRandom.setSeed(worldSeed());
                Time.setInternalTime(state.tick);
                Time.time = (float)state.tick;
            }
            restoredRandom = false;
        });
    }

    private static void reset(){
        worldGeneration++;
        frameStart = Long.MIN_VALUE;
        worldTasks.clear();
        pending = 0;
        level = frameTicks = 0;
        FlarePresentation.reset();
    }

    /** An authoritative desktop world or one of its offline sector simulations. */
    public static boolean worldClock(){
        return net != null && !net.client() && (!headless || FlareInvasionWorker.running());
    }

    public static boolean schedulesWorld(){
        return !headless && state.isGame() && worldClock();
    }

    public static long workMillis(){
        return worldClock() ? state.updateId * 1000L / 60L : Time.millis();
    }

    /** Map construction may use random offsets before the first tick can run. */
    public static Rand beginWorldLoad(){
        Rand previous = Mathf.rand;
        if(worldClock()) Mathf.rand = new Rand(worldSeed());
        return previous;
    }

    private static long worldSeed(){
        long seed = state.map == null ? 0 : state.map.name().hashCode();
        return state.hasSector() ? 31 * seed + state.getSector().id : seed;
    }

    public static double logicRandom(Rand vanilla){
        return (worldClock() ? worldRandom : vanilla).nextDouble();
    }

    public static void post(Runnable action){
        if(worldClock() && state.isGame()){
            worldTasks.post(action);
        }else{
            Core.app.post(action);
        }
    }

    public static void writeRandom(StringMap tags){
        if(worldClock()){
            tags.put(randomA, Long.toString(worldRandom.getState(0)));
            tags.put(randomB, Long.toString(worldRandom.getState(1)));
        }
    }

    public static void readRandom(StringMap tags){
        restoredRandom = false;
        if(!worldClock() || !tags.containsKey(randomA) || !tags.containsKey(randomB)) return;
        try{
            long a = Long.parseLong(tags.get(randomA)), b = Long.parseLong(tags.get(randomB));
            if((a | b) == 0) return;
            worldRandom.setState(a, b);
            restoredRandom = true;
        }catch(NumberFormatException ignored){
            // Older or third-party saves can start a fresh random stream.
        }
    }

    public static void idle(){
        frameStart = Long.MIN_VALUE;
        pending = 0;
        frameTicks = level = 0;
    }

    public static void update(Runnable worldUpdate){
        long now = Time.nanos();
        double elapsed = frameStart == Long.MIN_VALUE ? 0 : (now - frameStart) / 1_000_000_000.0;
        frameStart = now;
        frameTicks = 0;
        frameInterpolation = interpolation();
        if(level != 0 && !canChangeSpeed()) changeLevel(0);
        if(!state.isPlaying()){
            frameStart = Long.MIN_VALUE;
            pending = Math.min(pending, 1);
            return;
        }
        advance(elapsed, now, worldUpdate);
    }

    static void advance(double elapsed, long now, Runnable worldUpdate){
        int generation = worldGeneration;
        pending = Math.min(backlogLimit, pending + Math.max(0, elapsed) * ticksPerSecond * multiplier(level));
        while(pending + 1e-9 >= 1 && state.isPlaying() && generation == worldGeneration){
            if(frameTicks > 0 && Time.timeSinceNanos(now) >= frameBudget) break;
            if(!LauncherMods.improvedComputationEnabled() && state.isCampaign() &&
                !FlareInvasions.canAdvance(universe.isTurnDue())) break;
            pending = Math.max(0, pending - 1);
            runStep(worldUpdate, true);
            if(generation != worldGeneration) return;
            frameTicks++;
        }
        // Keep simulation steps intact and let excess wall-clock demand expire.
        pending = Math.min(pending, 1);
    }

    static void runStep(Runnable worldUpdate, boolean managePhysics){
        float presentationDelta = Time.delta;
        Rand presentationRandom = Mathf.rand;
        int generation = worldGeneration;
        Time.delta = 1f;
        Mathf.rand = worldRandom;
        try{
            if(managePhysics) FlarePresentation.capture();
            worldTasks.run();
            if(!state.isPlaying() || generation != worldGeneration) return;
            if(managePhysics) asyncCore.begin();
            try{
                worldUpdate.run();
                if(managePhysics && generation == worldGeneration && state.isPlaying()){
                    renderer.advanceLaunchClock();
                }
            }finally{
                if(managePhysics) asyncCore.endTick();
            }
        }finally{
            Mathf.rand = presentationRandom;
            Time.delta = presentationDelta;
        }
    }

    public static float interpolation(){
        return (float)Math.min(pending, 1);
    }

    public static boolean accelerated(){
        return level > 0;
    }

    public static float presentationAdvance(){
        return frameTicks + interpolation() - frameInterpolation;
    }

    private static double multiplier(int value){
        return Math.scalb(1.0, value);
    }

    private static boolean canChangeSpeed(){
        return LauncherMods.timeControlEnabled() && !net.client();
    }

    static boolean canIncrease(){
        return canChangeSpeed() && level < maxLevel;
    }

    private static void changeLevel(int value){
        level = value;
        pending = Math.min(pending, 1);
    }

    public static void addControls(Table parent){
        final float controlHeight = 32f, margin = 5f, height = controlHeight + 2f * margin;
        var tooltipPanel = (NinePatchDrawable)Tex.buttonEdge2;
        var row = new Table(new BaseDrawable(tooltipPanel){
            @Override
            public void draw(float x, float y, float width, float height){
                float scale = Scl.scl(1f);
                // Draw the tile information panel from its opposite corner.
                tooltipPanel.getPatch().draw(x + width, y + height, 0f, 0f,
                    width / scale, height / scale, -scale, -scale, 0f);
            }
        });
        // The rotated panel has a lower border; center the controls in the visible interior.
        row.left().margin(margin - 3f, margin, margin + 3f, margin);
        row.name = "flare-time-controls";
        row.defaults().height(controlHeight);
        var resetStyle = new ImageButtonStyle(Styles.clearNonei);
        resetStyle.imageUpColor = Pal.accent;
        resetStyle.imageDisabledColor = Pal.accent;
        // The default font adds a two-pixel shadow to each glyph.
        float resetIconSize = (Fonts.def.getData().getGlyph('0').height - 2f) / Scl.scl(1f);
        var resetIcon = new TextureRegionDrawable(Icon.refresh.getRegion());
        row.button(resetIcon, resetStyle, resetIconSize, () -> {
            if(canChangeSpeed()) changeLevel(0);
        }).disabled(button -> !canChangeSpeed() || level == 0).width(30f).name("flare-time-reset");
        row.button("−", Styles.cleart, () -> {
            if(canChangeSpeed() && level > minLevel) changeLevel(level - 1);
        }).disabled(button -> !canChangeSpeed() || level <= minLevel).width(30f);
        var step = new Label("0");
        step.setColor(Pal.accent);
        step.update(() -> {
            int effective = canChangeSpeed() ? level : 0;
            step.setText(effective > 0 ? "+" + effective : Integer.toString(effective));
            step.setColor(effective == 0 ? Pal.accent : Color.white);
        });
        step.name = "flare-time-level";
        step.setAlignment(Align.center);
        row.add(step).width(28f);
        row.button("+", Styles.cleart, () -> {
            if(canIncrease()) changeLevel(level + 1);
        }).disabled(button -> !canIncrease()).width(30f);
        row.label(() -> {
            int effective = canChangeSpeed() ? level : 0;
            return effective < 0 ? "(×1/" + (1 << -effective) + ")" : "(×" + (1 << effective) + ")";
        }).padLeft(4f).padRight(9f).left().get().name = "flare-time-rate";
        // A hidden Table still occupies its cell, so remove its height when the mod is off.
        var cell = parent.add(row).left();
        row.visible = LauncherMods.timeControlEnabled();
        row.visible(() -> {
            boolean enabled = LauncherMods.timeControlEnabled();
            if(row.visible != enabled){
                cell.height(enabled ? height : 0f);
                parent.invalidateHierarchy();
            }
            return enabled;
        });
        cell.height(LauncherMods.timeControlEnabled() ? height : 0f);
        parent.row();
    }
}
