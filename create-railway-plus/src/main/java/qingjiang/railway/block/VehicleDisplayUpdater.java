package qingjiang.railway.block;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import qingjiang.railway.dispatch.DispatchBridge;
import qingjiang.railway.dispatch.DispatchSnapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 车载走字屏 ↔ Create 列车绑定与实时刷新。
 * 服务端定时扫描已加载的走字屏，按车厢实体包围盒判定所属列车，
 * 再把列车名、下一站与调度快照推算的 ETA 时刻回写到方块实体并同步客户端。
 */
public final class VehicleDisplayUpdater {

    private VehicleDisplayUpdater() {}

    /** 各车上一次播报到站，用于识别到站跳变，避免同一站重复广播。 */
    private static final Map<String, String> LAST_STATION = new HashMap<>();

    public static void tick(MinecraftServer server) {
        if (server == null) return;
        List<DispatchBridge.TrainView> trains = DispatchBridge.collectTrains();
        if (trains.isEmpty()) return;

        Map<UUID, DispatchBridge.TrainView> carriageToTrain = new HashMap<>();
        for (DispatchBridge.TrainView view : trains) {
            for (String carriage : view.carriageEntities) {
                try {
                    carriageToTrain.put(UUID.fromString(carriage), view);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        if (carriageToTrain.isEmpty()) return;

        // 跨维度收集车厢实体，避免每个走字屏反复遍历所有维度。
        Map<UUID, Entity> carriages = new HashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (carriageToTrain.containsKey(entity.getUUID())) {
                    carriages.put(entity.getUUID(), entity);
                }
            }
        }

        announceArrivals(server, trains, carriages);

        for (VehicleDisplayBlockEntity display : VehicleDisplayBlockEntity.active()) {
            if (display.getLevel() == null || display.getLevel().isClientSide()) continue;
            Vec3 center = Vec3.atCenterOf(display.getBlockPos());
            DispatchBridge.TrainView view = null;
            double bestDist = Double.MAX_VALUE;
            for (Map.Entry<UUID, Entity> entry : carriages.entrySet()) {
                Entity entity = entry.getValue();
                if (entity == null || !entity.isAlive()) continue;
                boolean inside = entity.getBoundingBox().contains(center);
                double dist = entity.position().distanceTo(center);
                if (inside) {
                    view = carriageToTrain.get(entry.getKey());
                    break;
                }
                // 车厢内部方块未必落在实体包围盒内，按 3 格距离兜底绑定最近车厢。
                if (dist <= 3.0D && dist < bestDist) {
                    bestDist = dist;
                    view = carriageToTrain.get(entry.getKey());
                }
            }
            if (view == null) {
                display.setAuto("", "", "", "");
                continue;
            }
            String next = view.nextStationName == null ? "" : view.nextStationName;
            String destination = view.stationName != null && !view.stationName.isEmpty()
                    ? view.stationName : next;
            String eta = DispatchSnapshot.etaClockFor(view);
            List<String> stops = view.scheduleStations == null ? List.of() : view.scheduleStations;
            String marker = !next.isEmpty() ? next : view.stationName;
            int nextIndex = -1;
            if (!marker.isEmpty()) {
                for (int i = 0; i < stops.size(); i += 1) {
                    if (marker.equals(stops.get(i))) { nextIndex = i; break; }
                }
            }
            display.setAuto(view.name, destination, next, eta, stops, nextIndex);
        }
    }

    /**
     * 到站广播：识别列车当前停靠站相对上一帧发生跳变时，向车厢附近玩家推送播报文字，
     * 并在车厢位置播放到站铃音。列车消失后清理其播报状态。
     */
    private static void announceArrivals(MinecraftServer server, List<DispatchBridge.TrainView> trains,
                                         Map<UUID, Entity> carriages) {
        Set<String> alive = new HashSet<>();
        for (DispatchBridge.TrainView view : trains) {
            if (view.id == null || view.id.isEmpty()) continue;
            alive.add(view.id);
            String station = view.stationName == null ? "" : view.stationName;
            if (station.isEmpty()) continue;
            String previous = LAST_STATION.get(view.id);
            if (station.equals(previous)) continue;
            LAST_STATION.put(view.id, station);

            List<Entity> cars = new ArrayList<>();
            for (String carriageId : view.carriageEntities) {
                try {
                    Entity car = carriages.get(UUID.fromString(carriageId));
                    if (car != null && car.isAlive()) cars.add(car);
                } catch (IllegalArgumentException ignored) {
                }
            }
            if (cars.isEmpty()) continue;

            Component message = Component.literal("【到站广播】" + view.name + " 已到达 " + station
                    + " 站，下车请带好随身物品").withStyle(ChatFormatting.AQUA);
            for (ServerLevel level : server.getAllLevels()) {
                for (ServerPlayer player : level.players()) {
                    Vec3 pos = player.position();
                    boolean near = false;
                    for (Entity car : cars) {
                        if (car.level() == level
                                && (car.getBoundingBox().contains(pos) || car.position().distanceTo(pos) <= 5.0D)) {
                            near = true;
                            break;
                        }
                    }
                    if (near) player.displayClientMessage(message, false);
                }
            }
            for (Entity car : cars) {
                car.level().playSound(null, car.blockPosition(), SoundEvents.BELL_BLOCK,
                        SoundSource.PLAYERS, 0.9F, 1.0F);
            }
        }
        LAST_STATION.keySet().retainAll(alive);
    }
}
