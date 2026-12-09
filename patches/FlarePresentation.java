package mindustry.graphics;

import arc.Core;
import arc.math.Mathf;
import arc.math.geom.Position;
import arc.struct.IntMap;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.core.FlareTime;
import mindustry.gen.Groups;
import mindustry.gen.Player;
import mindustry.gen.Posc;
import mindustry.gen.Unit;

import static mindustry.Vars.tilesize;

/** Holds the pose before the last fixed tick, solely for drawing the next frame. */
public final class FlarePresentation{
    private static final Seq<Pose> poses = new Seq<>();
    private static final IntMap<Pose> units = new IntMap<>();
    private static int count, drawDepth;
    private static boolean captured, posesApplied;
    private static float actualTime;

    private FlarePresentation(){}

    public static void reset(){
        count = 0;
        captured = false;
        poses.clear();
        units.clear();
    }

    public static void capture(){
        int lastCount = count;
        count = 0;
        captured = true;
        units.clear();
        for(Unit unit : Groups.unit){
            var pose = capture(unit);
            pose.rotation = unit.rotation;
            units.put(unit.id, pose);
        }
        for(var bullet : Groups.bullet) capture(bullet);
        for(int i = count; i < lastCount; i++) poses.get(i).entity = null;
    }

    private static Pose capture(Posc entity){
        if(count == poses.size) poses.add(new Pose());
        var pose = poses.get(count++);
        pose.entity = entity;
        pose.id = entity.id();
        pose.x = entity.x();
        pose.y = entity.y();
        return pose;
    }

    /** Draw callbacks may be sorted and deferred, so the pose lasts through the render flush. */
    public static void begin(){
        if(drawDepth++ > 0) return;
        if(!captured || !FlareTime.schedulesWorld()) return;
        float alpha = FlareTime.interpolation();
        if(alpha >= 1f) return;
        posesApplied = true;
        actualTime = Time.time;
        Time.time = Math.max(0f, actualTime - 1f + alpha);
        for(int i = 0; i < count; i++){
            var pose = poses.get(i);
            var entity = pose.entity;
            if(!pose.matches(entity)) continue;
            pose.actualX = entity.x();
            pose.actualY = entity.y();
            pose.applied = true;
            entity.x(Mathf.lerp(pose.x, pose.actualX, alpha));
            entity.y(Mathf.lerp(pose.y, pose.actualY, alpha));
            if(entity instanceof Unit unit){
                pose.actualRotation = unit.rotation;
                unit.rotation = Mathf.slerp(pose.rotation, pose.actualRotation, alpha);
            }
        }
    }

    public static void end(){
        if(--drawDepth > 0 || !posesApplied) return;
        posesApplied = false;
        Time.time = actualTime;
        for(int i = 0; i < count; i++){
            var pose = poses.get(i);
            if(!pose.applied) continue;
            pose.applied = false;
            var entity = pose.entity;
            // A removed, pooled entity can already have been repurposed.
            if(entity.id() != pose.id) continue;
            entity.x(pose.actualX);
            entity.y(pose.actualY);
            if(entity instanceof Unit unit) unit.rotation = pose.actualRotation;
        }
    }

    public static void followCamera(Position target){
        float x = target.getX(), y = target.getY();
        Unit unit = target instanceof Player player && !player.dead() ? player.unit()
            : target instanceof Unit other ? other : null;
        if(unit != null){
            x = unit.x;
            y = unit.y;
            var pose = units.get(unit.id);
            if(pose != null && pose.matches(unit)){
                float alpha = FlareTime.interpolation();
                x = Mathf.lerp(pose.x, x, alpha);
                y = Mathf.lerp(pose.y, y, alpha);
            }
        }

        if(!Core.settings.getBool("smoothcamera")){
            Core.camera.position.set(x, y);
        }else if(FlareTime.accelerated()){
            // Follow the time the world actually advanced, leaving some easing at very high speeds.
            float elapsed = Math.max(Time.delta, FlareTime.presentationAdvance());
            float blend = 1f - (float)Math.pow(.92, elapsed);
            Core.camera.position.lerp(x, y, Math.min(blend, .85f));
        }else{
            Core.camera.position.lerpDelta(x, y, .08f);
        }
    }

    private static final class Pose{
        Posc entity;
        int id;
        float x, y, rotation;
        float actualX, actualY, actualRotation;
        boolean applied;

        boolean matches(Posc candidate){
            if(entity != candidate || entity.id() != id || !entity.isAdded()) return false;
            // Large unit jumps are teleports. Keep both the sprite and its camera at the destination.
            if(entity instanceof Unit unit){
                float limit = Math.max(tilesize * 5f, unit.vel.len() * 2f);
                return Mathf.within(x, y, unit.x, unit.y, limit);
            }
            return true;
        }
    }
}
