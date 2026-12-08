package mindustry.game;

import arc.math.Mathf;
import arc.struct.ObjectFloatMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.ai.Astar;
import mindustry.ai.ItemUnitStance;
import mindustry.ai.UnitCommand;
import mindustry.ai.UnitStance;
import mindustry.ai.types.CommandAI;
import mindustry.ai.types.MinerAI;
import mindustry.gen.Building;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.graphics.LauncherMods;
import mindustry.type.Item;
import mindustry.type.Sector;
import mindustry.type.UnitType;
import mindustry.world.Tile;

import static mindustry.Vars.*;

/** Production estimates for parked mining units in sectors without an active attack. */
public final class FlareCampaign{
    private FlareCampaign(){}

    public static class Mining{
        public ObjectMap<Item, SectorInfo.ExportStat> deliveries = new ObjectMap<>();
        public Seq<Miner> miners = new Seq<>();
        public ObjectFloatMap<Item> fractions = new ObjectFloatMap<>();
        public boolean ready;

        transient int samples;
        transient int[] delivered;
    }

    public static class Miner{
        public ObjectFloatMap<Item> rates = new ObjectFloatMap<>();
    }

    static Mining beginSample(SectorInfo info){
        if(!enabled()){
            info.flareMining = null;
            return null;
        }
        return mining(info);
    }

    static void endSample(Mining mining, int window){
        if(mining == null) return;
        if(!mining.ready && ++mining.samples >= window) mining.ready = true;
        java.util.Arrays.fill(mining.delivered, 0);
    }

    public static void recordDelivery(SectorInfo info, Teamc source, Item item, int amount){
        if(enabled() && source instanceof Unit unit && automated(unit)){
            mining(info).delivered[item.id] += amount;
        }
    }

    private static Mining mining(SectorInfo info){
        if(info.flareMining == null){
            info.flareMining = new Mining();
            // An existing production history must be replaced by tracked samples before it can be split.
            info.flareMining.ready = !info.production.values().toSeq().contains(stat -> stat.mean != 0f);
        }
        Mining mining = info.flareMining;
        if(mining.delivered == null) mining.delivered = new int[content.items().size];
        return mining;
    }

    static void snapshot(SectorInfo info){
        Mining mining = info.flareMining;
        if(!enabled()){
            info.flareMining = null;
            return;
        }
        if(mining == null || !mining.ready) return;

        mining.miners.clear();
        var routes = new ObjectMap<Route, Float>();
        var team = state.rules.defaultTeam;
        for(Unit unit : team.data().units){
            if(!automated(unit) || !unit.canMine() || unit.type.itemCapacity <= 0 || unit.dead()) continue;
            Building core = unit.closestCore();
            if(core == null) continue;

            var miner = new Miner();
            for(Item item : content.items()){
                if(!unit.canMine(item) || !requested(unit, item)) continue;
                var key = new Route(unit.type, core.pos(), item);
                Float distance = routes.get(key);
                if(distance == null){
                    Tile ore = unit.type.mineFloor ? indexer.findClosestOre(core.x, core.y, item) : null;
                    if(ore == null && unit.type.mineWalls) ore = indexer.findClosestWallOre(core.x, core.y, item);
                    distance = ore == null || unit.getMineResult(ore) != item
                        ? Float.POSITIVE_INFINITY : routeDistance(unit, core, ore);
                    routes.put(key, distance);
                }

                float speed = unit.type.speed;
                if(!Float.isFinite(distance) || (distance > 0f && speed <= 0f)) continue;
                float miningSpeed = unit.type.mineSpeed * state.rules.unitMineSpeed(unit.team());
                float hardness = unit.type.mineHardnessScaling ? item.hardness * 15f : 15f;
                float ticksPerItem = (float)Math.ceil((50f + hardness) / miningSpeed);
                int capacity = unit.type.itemCapacity;
                float cycle = capacity * ticksPerItem + (distance == 0f ? 0f : 2f * distance / speed);
                float rate = capacity * 60f / cycle;
                if(Float.isFinite(rate) && rate > 0f) miner.rates.put(item, rate);
            }
            if(miner.rates.size > 0) mining.miners.add(miner);
        }
    }

    static boolean runIdleProduction(Sector sector, int elapsedSeconds){
        SectorInfo info = sector.info;
        Mining mining = info.flareMining;
        if(!enabled() || !sector.hasBase() || sector.isAttacked() || sector.isBeingPlayed() ||
            mining == null || !mining.ready) return false;

        // Keep factory and consumption statistics, replacing measured miner deliveries with their ordered routes.
        info.production.each((item, stat) -> {
            var observed = mining.deliveries.get(item);
            float base = stat.mean - (observed == null ? 0f : observed.mean);
            info.items.add(item, Math.min((int)(base * elapsedSeconds), info.storageCapacity - info.items.get(item)));
        });
        info.items.checkNegative();

        // MinerAI reviews its chosen ore every four seconds. Each miner works on one ore at a time.
        for(int remaining = elapsedSeconds; remaining > 0; remaining -= 4){
            int step = Math.min(remaining, 4);
            for(Miner miner : mining.miners){
                Item target = null;
                float lowest = info.storageCapacity;
                float rate = 0f;
                for(var route : miner.rates.entries()){
                    float stored = info.items.get(route.key) + mining.fractions.get(route.key, 0f);
                    if(route.value > 0f && Float.isFinite(route.value) &&
                        (stored < lowest || (target != null && stored == lowest && route.key.id < target.id))){
                        lowest = stored;
                        target = route.key;
                        rate = route.value;
                    }
                }
                if(target == null) continue;
                int space = info.storageCapacity - info.items.get(target);
                float earned = mining.fractions.get(target, 0f) + rate * step;
                int added = Math.min(space, (int)earned);
                info.items.add(target, added);
                mining.fractions.put(target, added == space ? 0f : earned - added);
            }
        }
        return true;
    }

    private static boolean enabled(){
        return !net.active() && LauncherMods.campaignMiningEnabled();
    }

    private static boolean automated(Unit unit){
        if(unit.isPlayer()) return false;
        var controller = unit.controller();
        return controller instanceof MinerAI ||
            controller instanceof CommandAI command && command.currentCommand() == UnitCommand.mineCommand;
    }

    private static boolean requested(Unit unit, Item item){
        if(unit.controller() instanceof CommandAI command && !command.hasStance(UnitStance.mineAuto)){
            var stance = ItemUnitStance.getByItem(item);
            return stance != null && command.hasStance(stance);
        }
        return unit.type.mineItems.contains(item, true);
    }

    private static float routeDistance(Unit unit, Building core, Tile ore){
        if(unit.type.flying || unit.type.boostWhenMining){
            return Math.max(0f, core.dst(ore.worldx(), ore.worldy()) - unit.type.range - unit.type.mineRange / 2f);
        }

        Tile unload = approach(unit, core.x, core.y, ore.worldx(), ore.worldy(), unit.type.range);
        Tile mine = approach(unit, ore.worldx(), ore.worldy(), core.x, core.y, unit.type.mineRange / 2f);
        if(unload == null || mine == null) return Float.POSITIVE_INFINITY;
        if(unload == mine) return 0f;

        var path = Astar.pathfind(unload, mine, tile -> 1f, tile -> !unit.isPathImpassable(tile.x, tile.y));
        return path.isEmpty() ? Float.POSITIVE_INFINITY : path.size * tilesize;
    }

    private static Tile approach(Unit unit, float centerX, float centerY, float targetX, float targetY, float range){
        int minX = Math.max(0, (int)Math.floor((centerX - range) / tilesize));
        int minY = Math.max(0, (int)Math.floor((centerY - range) / tilesize));
        int maxX = Math.min(world.width() - 1, (int)Math.ceil((centerX + range) / tilesize));
        int maxY = Math.min(world.height() - 1, (int)Math.ceil((centerY + range) / tilesize));
        Tile best = null;
        float distance = Float.POSITIVE_INFINITY;
        for(int y = minY; y <= maxY; y++){
            for(int x = minX; x <= maxX; x++){
                Tile tile = world.tile(x, y);
                if(tile == null || unit.isPathImpassable(x, y) ||
                    Mathf.dst2(centerX, centerY, tile.worldx(), tile.worldy()) > range * range) continue;
                float candidate = Mathf.dst2(targetX, targetY, tile.worldx(), tile.worldy());
                if(candidate < distance){
                    best = tile;
                    distance = candidate;
                }
            }
        }
        return best;
    }

    private record Route(UnitType type, int core, Item item){}
}
