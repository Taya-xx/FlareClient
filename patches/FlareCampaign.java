package mindustry.game;

import arc.math.Mathf;
import arc.math.geom.Geometry;
import arc.struct.ObjectFloatMap;
import arc.struct.ObjectMap;
import arc.struct.Seq;
import mindustry.ai.ItemUnitStance;
import mindustry.ai.UnitCommand;
import mindustry.ai.UnitStance;
import mindustry.ai.types.CommandAI;
import mindustry.ai.types.MinerAI;
import mindustry.content.Blocks;
import mindustry.gen.Teamc;
import mindustry.gen.Unit;
import mindustry.graphics.LauncherMods;
import mindustry.type.Item;
import mindustry.type.Sector;
import mindustry.type.UnitType;
import mindustry.world.Tile;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;

import java.util.Arrays;

import static mindustry.Vars.*;

/** Production estimates for parked mining units in sectors without an active attack. */
public final class FlareCampaign{
    private FlareCampaign(){}

    public static class Mining{
        public ObjectMap<Item, SectorInfo.ExportStat> deliveries = new ObjectMap<>();
        public ObjectMap<Item, SectorInfo.ExportStat> nonMiningFlow = new ObjectMap<>();
        public Seq<Miner> miners = new Seq<>();
        public ObjectFloatMap<Item> fractions = new ObjectFloatMap<>();
        public boolean ready;

        transient int[] delivered;
    }

    public static class Miner{
        public ObjectFloatMap<Item> rates = new ObjectFloatMap<>();
    }

    /** Separates deliveries already included in the base game's production statistic. */
    static Mining beginDeliveryAccounting(SectorInfo info){
        if(!enabled()){
            info.flareMining = null;
            return null;
        }
        return mining(info);
    }

    static void sampleCoreFlow(SectorInfo info, Mining mining, Item item, int coreDelta){
        int delivered = mining.delivered[item.id];
        if(mining.ready){
            var flow = mining.nonMiningFlow.get(item);
            if(flow == null){
                flow = new SectorInfo.ExportStat();
                flow.mean = legacyFactoryRate(info, mining, item);
                mining.nonMiningFlow.put(item, flow);
            }
            // Separate core withdrawals and other deliveries before vanilla caps its production statistic.
            info.updateDelta(item, mining.nonMiningFlow, coreDelta - delivered);
        }
        info.updateDelta(item, mining.deliveries, delivered);
    }

    static void endDeliveryAccounting(Mining mining){
        if(mining == null) return;
        Arrays.fill(mining.delivered, 0);
    }

    public static void recordDelivery(SectorInfo info, Teamc source, Item item, int amount){
        if(enabled() && source instanceof Unit unit && automated(unit)){
            mining(info).delivered[item.id] += amount;
        }
    }

    private static Mining mining(SectorInfo info){
        if(info.flareMining == null){
            info.flareMining = new Mining();
            // A legacy sector may have combined factory and unit production in its history.
            info.flareMining.ready = !info.production.values().toSeq().contains(stat -> stat.mean != 0f);
        }
        Mining mining = info.flareMining;
        if(mining.delivered == null) mining.delivered = new int[content.items().size];
        return mining;
    }

    static void snapshot(SectorInfo info){
        if(!enabled()){
            info.flareMining = null;
            return;
        }
        Mining mining = mining(info);
        mining.miners.clear();
        var team = state.rules.defaultTeam;
        FlareMiningRoutes routes = null;
        for(Unit unit : team.data().units){
            if(!automated(unit) || !unit.canMine() || unit.type.itemCapacity <= 0 || unit.dead() || team.cores().isEmpty()) continue;
            if(routes == null) routes = new FlareMiningRoutes(team.cores());

            var miner = new Miner();
            for(Item item : content.items()){
                if(!requested(unit, item)) continue;
                float rate = routes.rate(unit, item);
                if(Float.isFinite(rate) && rate > 0f) miner.rates.put(item, rate);
            }
            if(miner.rates.size > 0) mining.miners.add(miner);
        }

        if(!mining.ready){
            seedLegacyDeliveries(info, mining);
            mining.ready = true;
        }
    }

    private static void seedLegacyDeliveries(SectorInfo info, Mining mining){
        // Old saves combine both sources. Estimate the overlapping part only once.
        int seconds = (int)(turnDuration / 60);
        double[] projectedMining = new double[content.items().size];
        projectProduction(info, mining, seconds, projectedMining);
        info.production.each((item, stat) -> {
            float overlap = Math.min(stat.mean, (float)(projectedMining[item.id] / seconds));
            if(overlap <= 0f) return;
            var measured = mining.deliveries.get(item, SectorInfo.ExportStat::new);
            if(overlap > measured.mean){
                measured.mean = overlap;
                measured.means.fill(overlap);
                measured.loaded = true;
            }
        });
    }

    static boolean runIdleProduction(Sector sector, int elapsedSeconds){
        Mining mining = idleMining(sector);
        if(mining == null) return false;
        if(elapsedSeconds <= 0) return true;

        SectorInfo info = sector.info;
        double[] balances = projectProduction(info, mining, elapsedSeconds, null);
        for(Item item : content.items()){
            double balance = balances[item.id];
            int stored = (int)balance;
            info.items.set(item, stored);
            float fraction = (float)(balance - stored);
            if(fraction > 0f){
                mining.fractions.put(item, fraction);
            }else{
                mining.fractions.remove(item, 0f);
            }
        }
        return true;
    }

    /** The next turn's net production rate before storage limits. */
    public static ObjectMap<Item, SectorInfo.ExportStat> productionStats(Sector sector){
        SectorInfo info = sector.info;
        Mining mining = idleMining(sector);
        if(mining == null) return info.production;

        int seconds = (int)(turnDuration / 60);
        double[] projectedMining = new double[content.items().size];
        projectProduction(info, mining, seconds, projectedMining);
        var stats = new ObjectMap<Item, SectorInfo.ExportStat>();
        for(Item item : content.items()){
            double rate = factoryRate(info, mining, item) + projectedMining[item.id] / seconds;
            if(rate != 0d){
                var stat = new SectorInfo.ExportStat();
                stat.mean = (float)rate;
                stats.put(item, stat);
            }
        }
        return stats;
    }

    private static Mining idleMining(Sector sector){
        Mining mining = sector.info.flareMining;
        if(!enabled() || !sector.hasBase() || sector.isAttacked() || sector.isBeingPlayed() ||
            mining == null || !mining.ready) return null;
        if(mining.miners.any() || mining.fractions.size > 0) return mining;
        for(var observed : mining.deliveries.values()){
            if(observed.mean != 0f) return mining;
        }
        return null;
    }

    private static double storedBalance(SectorInfo info, Mining mining, Item item){
        double stored = info.items.get(item) + (double)mining.fractions.get(item, 0f);
        return Math.max(0d, Math.min(info.storageCapacity, stored));
    }

    private static float factoryRate(SectorInfo info, Mining mining, Item item){
        var flow = mining.nonMiningFlow.get(item);
        if(flow == null || !Float.isFinite(flow.mean)) return legacyFactoryRate(info, mining, item);
        var raw = info.rawProduction.get(item);
        return raw == null ? flow.mean : Math.min(flow.mean, raw.mean);
    }

    private static float legacyFactoryRate(SectorInfo info, Mining mining, Item item){
        var total = info.production.get(item);
        if(total == null) return 0f;
        var measured = mining.deliveries.get(item);
        float rate = total.mean - (measured == null ? 0f : measured.mean);
        return Float.isFinite(rate) ? rate : 0f;
    }

    private static double[] projectProduction(SectorInfo info, Mining mining, int elapsedSeconds, double[] projectedMining){
        var items = content.items();
        double[] balances = new double[items.size];
        double[] rates = new double[items.size];

        for(Item item : items){
            balances[item.id] = storedBalance(info, mining, item);
            rates[item.id] = factoryRate(info, mining, item);
        }

        // MinerAI revisits its choice every four seconds and works on one ore at a time.
        for(int remaining = elapsedSeconds; remaining > 0; remaining -= 4){
            int step = Math.min(remaining, 4);
            for(int i = 0; i < balances.length; i++){
                balances[i] += rates[i] * step;
            }

            for(Miner miner : mining.miners){
                Item target = null;
                double lowest = info.storageCapacity;
                float rate = 0f;
                for(var route : miner.rates.entries()){
                    double stored = Math.max(0d, balances[route.key.id]);
                    if(route.value > 0f && Float.isFinite(route.value) &&
                        (stored < lowest || (target != null && stored == lowest && route.key.id < target.id))){
                        lowest = stored;
                        target = route.key;
                        rate = route.value;
                    }
                }
                if(target != null){
                    double amount = (double)rate * step;
                    balances[target.id] += amount;
                    if(projectedMining != null) projectedMining[target.id] += amount;
                }
            }

            // A factory can consume this interval's mining output before storage is clamped.
            for(int i = 0; i < balances.length; i++){
                balances[i] = Math.max(0d, Math.min(info.storageCapacity, balances[i]));
            }
        }
        return balances;
    }

    private static boolean enabled(){
        return !net.client() && LauncherMods.campaignMiningEnabled();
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
}

/** Shortest usable mining trips in the sector being saved. */
final class FlareMiningRoutes{
    private final Seq<CoreBuild> cores;
    private final ObjectMap<Item, Seq<Tile>> ores = new ObjectMap<>();
    private final ObjectMap<UnitType, ObjectFloatMap<Item>> flyingDistances = new ObjectMap<>();
    private final ObjectMap<UnitType, GroundRoutes> groundPaths = new ObjectMap<>();

    FlareMiningRoutes(Seq<CoreBuild> cores){
        this.cores = cores;
        for(Tile tile : world.tiles){
            if(tile == null) continue;
            Item item = tile.block() == Blocks.air ? tile.drop() : tile.wallDrop();
            if(item != null) ores.get(item, Seq::new).add(tile);
        }
    }

    private static boolean boosts(UnitType type){
        return !type.flying && type.canBoost && type.boostWhenMining;
    }

    float rate(Unit unit, Item item){
        var candidates = ores.get(item);
        if(candidates == null || !unit.canMine(item)) return 0f;

        UnitType type = unit.type;
        boolean boosted = boosts(type);
        boolean airborne = type.flying || boosted;
        float distance = airborne ? flyingDistance(unit, item, candidates)
            : groundPaths.get(type, GroundRoutes::new).distance(unit, item, candidates);
        if(!Float.isFinite(distance)) return 0f;

        double speed = type.speed * (boosted ? type.boostMultiplier : 1f);
        double miningSpeed = type.mineSpeed * state.rules.unitMineSpeed(unit.team());
        if(miningSpeed <= 0d || (distance > 0f && speed <= 0d)) return 0f;
        double hardness = type.mineHardnessScaling ? item.hardness * 15d : 15d;
        double ticksPerItem = Math.ceil((50d + hardness) / miningSpeed);
        int load = type.itemCapacity;
        double cycle = load * ticksPerItem + 1d;
        if(distance > 0f) cycle += 2d * travelTicks(distance, speed, type.accel);
        return (float)(load * 60d / cycle);
    }

    private static double travelTicks(float distance, double speed, float accel){
        // Accelerate to cruising speed before covering the rest of each leg.
        if(accel <= 0f) return distance / speed;
        double rampTicks = 1d / accel;
        double rampDistance = speed * rampTicks / 2d;
        return distance <= rampDistance ? Math.sqrt(2d * distance / (speed * accel))
            : rampTicks + (distance - rampDistance) / speed;
    }

    private float flyingDistance(Unit unit, Item item, Seq<Tile> candidates){
        var cached = flyingDistances.get(unit.type, ObjectFloatMap::new);
        if(cached.containsKey(item)) return cached.get(item, Float.POSITIVE_INFINITY);

        float distance = Float.POSITIVE_INFINITY;
        for(Tile ore : candidates){
            if(unit.getMineResult(ore) != item) continue;
            for(CoreBuild core : cores){
                float fromCore = Math.max(0f, core.dst(ore.worldx(), ore.worldy()) - unit.type.mineRange);
                float path = fromCore <= mineTransferRange ? 0f : Math.max(0f, fromCore - unit.type.range);
                distance = Math.min(distance, path);
            }
            if(distance == 0f) break;
        }
        cached.put(item, distance);
        return distance;
    }

    /** Four-way distances from core access tiles, reused for miners in the same connected area. */
    private final class GroundRoutes{
        private final int width = world.width(), height = world.height();
        private final int[] areas = new int[width * height], steps = new int[width * height];
        private final int[] queue = new int[width * height];
        private final boolean[] transfer = new boolean[width * height];
        private final Seq<ObjectFloatMap<Item>> distances = new Seq<>();

        GroundRoutes(){
            Arrays.fill(steps, -1);
            distances.add(new ObjectFloatMap<>());
        }

        float distance(Unit unit, Item item, Seq<Tile> candidates){
            Tile start = unit.tileOn();
            if(start == null || unit.isPathImpassable(start.x, start.y)) return Float.POSITIVE_INFINITY;

            int area = areas[start.array()];
            if(area == 0){
                area = distances.size;
                distances.add(new ObjectFloatMap<>());
                prepare(unit, start.array(), area);
            }

            var cached = distances.get(area);
            if(cached.containsKey(item)) return cached.get(item, Float.POSITIVE_INFINITY);

            int shortest = Integer.MAX_VALUE;
            float range = unit.type.mineRange;
            int radius = Mathf.ceil(range / tilesize);
            for(Tile ore : candidates){
                if(unit.getMineResult(ore) != item) continue;
                for(int y = Math.max(0, ore.y - radius); y <= Math.min(height - 1, ore.y + radius); y++){
                    for(int x = Math.max(0, ore.x - radius); x <= Math.min(width - 1, ore.x + radius); x++){
                        int index = x + y * width;
                        if(areas[index] != area ||
                            !Mathf.within(ore.worldx(), ore.worldy(), x * tilesize, y * tilesize, range)) continue;
                        if(transfer[index]){
                            cached.put(item, 0f);
                            return 0f;
                        }
                        if(steps[index] >= 0) shortest = Math.min(shortest, steps[index]);
                    }
                }
            }

            float distance = shortest == Integer.MAX_VALUE ? Float.POSITIVE_INFINITY : shortest * (float)tilesize;
            cached.put(item, distance);
            return distance;
        }

        private void prepare(Unit unit, int start, int area){
            int end = 1;
            queue[0] = start;
            areas[start] = area;
            for(int head = 0; head < end; head++){
                int index = queue[head], x = index % width, y = index / width;
                for(var direction : Geometry.d4){
                    int nx = x + direction.x, ny = y + direction.y;
                    if(!world.tiles.in(nx, ny)) continue;
                    int next = nx + ny * width;
                    if(areas[next] != 0) continue;
                    if(unit.isPathImpassable(nx, ny)){
                        areas[next] = -1;
                    }else{
                        areas[next] = area;
                        queue[end++] = next;
                    }
                }
            }

            int seeds = 0;
            for(int i = 0; i < end; i++){
                int index = queue[i];
                float x = index % width * tilesize, y = index / width * tilesize;
                float nearest = Float.POSITIVE_INFINITY;
                for(CoreBuild core : cores) nearest = Math.min(nearest, core.dst2(x, y));
                transfer[index] = nearest <= mineTransferRange * mineTransferRange;
                if(nearest <= unit.type.range * unit.type.range){
                    steps[index] = 0;
                    queue[seeds++] = index;
                }
            }

            for(int head = 0; head < seeds; head++){
                int index = queue[head], x = index % width, y = index / width;
                for(var direction : Geometry.d4){
                    int nx = x + direction.x, ny = y + direction.y;
                    if(!world.tiles.in(nx, ny)) continue;
                    int next = nx + ny * width;
                    if(areas[next] == area && steps[next] == -1){
                        steps[next] = steps[index] + 1;
                        queue[seeds++] = next;
                    }
                }
            }
        }
    }
}
