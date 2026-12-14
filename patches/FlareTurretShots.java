package mindustry.world.blocks.defense.turrets;

import arc.Events;
import arc.math.Mathf;
import arc.struct.Seq;
import arc.util.Time;
import mindustry.ctype.UnlockableContent;
import mindustry.entities.Mover;
import mindustry.entities.bullet.BulletType;
import mindustry.game.EventType.ResetEvent;
import mindustry.gen.Bullet;
import mindustry.io.SaveFileReader.CustomChunk;
import mindustry.io.SaveVersion;
import mindustry.world.blocks.defense.turrets.Turret.TurretBuild;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.LinkedHashSet;

import static mindustry.Vars.state;
import static mindustry.Vars.world;

/** Saves delayed shots without changing the base turret data or serializing bullets already in flight. */
public final class FlareTurretShots{
    private static final LinkedHashSet<Shot> pending = new LinkedHashSet<>();
    private static final String chunkName = "flare-turret-shots";

    private FlareTurretShots(){}

    public static void install(){
        Events.on(ResetEvent.class, event -> pending.clear());
        SaveVersion.addCustomChunk(chunkName, new CustomChunk(){
            @Override
            public boolean shouldWrite(){
                return !pending.isEmpty();
            }

            @Override
            public boolean writeNet(){
                return false;
            }

            @Override
            public void write(DataOutput out) throws IOException{
                var saved = new Seq<Shot>();
                for(var shot : pending){
                    if(shot.turret.isValid() && shot.ammo != null && canSave(shot.mover)) saved.add(shot);
                }
                out.writeByte(1);
                out.writeInt(saved.size);
                for(var shot : saved){
                    TurretBuild build = shot.turret;
                    out.writeInt(build.pos());
                    out.writeUTF(build.block.name);
                    out.writeUTF(shot.ammo);
                    out.writeFloat((float)Math.max(0d, shot.dueTick - state.tick));
                    out.writeFloat(shot.x);
                    out.writeFloat(shot.y);
                    out.writeFloat(shot.angle);
                    out.writeInt(shot.barrel);
                    out.writeInt(build.barrelCounter);
                    out.writeFloat(build.targetPos.x);
                    out.writeFloat(build.targetPos.y);
                    writeMover(out, shot.mover);
                }
            }

            @Override
            public void read(DataInput in) throws IOException{
                int version = in.readUnsignedByte();
                if(version != 1) throw new IOException("Unknown delayed turret shot format: " + version);
                int count = in.readInt();
                if(count < 0) throw new IOException("Invalid delayed turret shot count: " + count);
                for(int i = 0; i < count; i++){
                    int pos = in.readInt();
                    String blockName = in.readUTF(), ammo = in.readUTF();
                    float delay = in.readFloat(), x = in.readFloat(), y = in.readFloat(), angle = in.readFloat();
                    int barrel = in.readInt(), nextBarrel = in.readInt();
                    float targetX = in.readFloat(), targetY = in.readFloat();
                    Mover mover = readMover(in, 0);
                    if(world.build(pos) instanceof TurretBuild turret && turret.block.name.equals(blockName)){
                        BulletType type = ammoType((Turret)turret.block, ammo);
                        if(type == null || !Float.isFinite(delay) || delay < 0f) continue;
                        turret.barrelCounter = nextBarrel;
                        turret.targetPos.set(targetX, targetY);
                        turret.queuedBullets++;
                        schedule(new Shot(turret, type, ammo, state.tick + delay, x, y, angle, barrel, mover), delay);
                    }
                }
            }
        });
    }

    static void queue(TurretBuild turret, BulletType type, float x, float y, float angle, float delay, Mover mover){
        String ammo = ammoName((Turret)turret.block, type);
        schedule(new Shot(turret, type, ammo, state.tick + delay, x, y, angle, turret.barrelCounter, mover), delay);
    }

    private static void schedule(Shot shot, float delay){
        pending.add(shot);
        Time.run(delay, () -> {
            if(!pending.remove(shot)) return;
            TurretBuild turret = shot.turret;
            int nextBarrel = turret.barrelCounter;
            turret.barrelCounter = shot.barrel;
            try{
                turret.bullet(shot.type, shot.x, shot.y, shot.angle, shot.mover);
            }finally{
                turret.barrelCounter = nextBarrel;
            }
        });
    }

    private static arc.struct.ObjectMap<? extends UnlockableContent, BulletType> ammoTypes(Turret turret){
        if(turret instanceof ItemTurret item) return item.ammoTypes;
        if(turret instanceof LiquidTurret liquid) return liquid.ammoTypes;
        if(turret instanceof ContinuousLiquidTurret liquid) return liquid.ammoTypes;
        if(turret instanceof PayloadAmmoTurret payload) return payload.ammoTypes;
        return null;
    }

    private static BulletType fixedAmmo(Turret turret){
        if(turret instanceof PowerTurret power) return power.shootType;
        if(turret instanceof ContinuousTurret continuous) return continuous.shootType;
        return null;
    }

    private static String ammoName(Turret turret, BulletType type){
        var types = ammoTypes(turret);
        if(types == null) return fixedAmmo(turret) == type ? "" : null;
        for(var entry : types){
            if(entry.value == type) return entry.key.getContentType().name() + ":" + entry.key.name;
        }
        return null;
    }

    private static BulletType ammoType(Turret turret, String name){
        var types = ammoTypes(turret);
        if(types == null) return name.isEmpty() ? fixedAmmo(turret) : null;
        for(var entry : types){
            if(name.equals(entry.key.getContentType().name() + ":" + entry.key.name)) return entry.value;
        }
        return null;
    }

    public record HelixMover(float offset, float scale, float magnitude) implements Mover{
        @Override
        public void move(Bullet bullet){
            bullet.moveRelative(0f, Mathf.sin(bullet.time + offset, scale, magnitude));
        }
    }

    public static Mover combineMovers(Mover first, Mover second){
        if(first == null) return second;
        if(second == null) return first;
        return new CombinedMover(first, second);
    }

    private record CombinedMover(Mover first, Mover second) implements Mover{
        @Override
        public void move(Bullet bullet){
            first.move(bullet);
            second.move(bullet);
        }
    }

    private static boolean canSave(Mover mover){
        return mover == null || mover instanceof HelixMover ||
            mover instanceof CombinedMover pair && canSave(pair.first) && canSave(pair.second);
    }

    private static void writeMover(DataOutput out, Mover mover) throws IOException{
        if(mover == null){
            out.writeByte(0);
        }else if(mover instanceof HelixMover helix){
            out.writeByte(1);
            out.writeFloat(helix.offset);
            out.writeFloat(helix.scale);
            out.writeFloat(helix.magnitude);
        }else if(mover instanceof CombinedMover pair){
            out.writeByte(2);
            writeMover(out, pair.first);
            writeMover(out, pair.second);
        }else{
            throw new IOException("Unsupported delayed turret shot mover");
        }
    }

    private static Mover readMover(DataInput in, int depth) throws IOException{
        if(depth > 32) throw new IOException("Delayed turret shot mover is nested too deeply");
        return switch(in.readUnsignedByte()){
            case 0 -> null;
            case 1 -> new HelixMover(in.readFloat(), in.readFloat(), in.readFloat());
            case 2 -> combineMovers(readMover(in, depth + 1), readMover(in, depth + 1));
            default -> throw new IOException("Invalid delayed turret shot mover");
        };
    }

    private record Shot(TurretBuild turret, BulletType type, String ammo, double dueTick, float x, float y,
                        float angle, int barrel, Mover mover){
        @Override
        public boolean equals(Object other){
            return this == other;
        }

        @Override
        public int hashCode(){
            return System.identityHashCode(this);
        }
    }
}
