package qingjiang.railway.block;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import qingjiang.railway.dispatch.DispatchBridge;
import qingjiang.railway.dispatch.DispatchSnapshot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 车载走字屏 ↔ Create 列车绑定与实时刷新。
 * 服务端定时扫描已加载的走字屏，按车厢实体包围盒判定所属列车，
 * 再把列车名、下一站与调度快照推算的 ETA 时刻回写到方块实体并同步客户端。
 */
public final class VehicleDisplayUpdater {

    private VehicleDisplayUpdater() {}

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

        for (VehicleDisplayBlockEntity display : VehicleDisplayBlockEntity.active()) {
            if (display.getLevel() == null || display.getLevel().isClientSide()) continue;
            Vec3 center = Vec3.atCenterOf(display.getBlockPos());
            DispatchBridge.TrainView view = null;
            for (Map.Entry<UUID, Entity> entry : carriages.entrySet()) {
                Entity entity = entry.getValue();
                if (entity != null && entity.isAlive() && entity.getBoundingBox().contains(center)) {
                    view = carriageToTrain.get(entry.getKey());
                    break;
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
            display.setAuto(view.name, destination, next, eta);
        }
    }
}
