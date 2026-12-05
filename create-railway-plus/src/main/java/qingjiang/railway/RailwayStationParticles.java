package qingjiang.railway;

import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;

/** #130：用蓝色粒子勾勒已划定车站的范围边界，仅在玩家附近渲染，避免远处刷屏。 */
public final class RailwayStationParticles {
    private RailwayStationParticles() {}

    private static final DustParticleOptions BOUNDARY =
            new DustParticleOptions(new Vector3f(0.2F, 0.5F, 1.0F), 1.0F);
    private static final double NEAR_RADIUS = 48.0D;
    private static int counter;

    public static void tick(MinecraftServer server) {
        if (!RailwayConfig.stationParticles()) return;
        if (++counter % 10 != 0) return;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            ServerLevel level = player.serverLevel();
            String dimension = level.dimension().location().toString();
            for (RailwayStore.Station station : RailwayStore.stations().values()) {
                if (!station.dimension.equals(dimension)) continue;
                AABB box = boxOf(station).inflate(NEAR_RADIUS);
                if (!box.contains(player.position())) continue;
                spawnBoundary(level, station);
            }
        }
    }

    private static AABB boxOf(RailwayStore.Station s) {
        return new AABB(
                Math.min(s.x1, s.x2), Math.min(s.y1, s.y2), Math.min(s.z1, s.z2),
                Math.max(s.x1, s.x2), Math.max(s.y1, s.y2), Math.max(s.z1, s.z2));
    }

    private static void spawnBoundary(ServerLevel level, RailwayStore.Station s) {
        int x1 = Math.min(s.x1, s.x2), x2 = Math.max(s.x1, s.x2);
        int y1 = Math.min(s.y1, s.y2), y2 = Math.max(s.y1, s.y2);
        int z1 = Math.min(s.z1, s.z2), z2 = Math.max(s.z1, s.z2);

        // 底面四条边
        edge(level, x1, y1, z1, x2, y1, z1);
        edge(level, x1, y1, z2, x2, y1, z2);
        edge(level, x1, y1, z1, x1, y1, z2);
        edge(level, x2, y1, z1, x2, y1, z2);

        // 四角立柱
        pillar(level, x1, y1, z1, y2);
        pillar(level, x1, y1, z2, y2);
        pillar(level, x2, y1, z1, y2);
        pillar(level, x2, y1, z2, y2);
    }

    private static void edge(ServerLevel level, int ax, int ay, int az, int bx, int by, int bz) {
        int steps = Math.max(Math.max(Math.abs(bx - ax), Math.abs(bz - az)), 1) / 2;
        for (int i = 0; i <= steps; i++) {
            double t = steps == 0 ? 0 : (double) i / steps;
            double x = ax + (bx - ax) * t + 0.5D;
            double y = ay + (by - ay) * t + 0.1D;
            double z = az + (bz - az) * t + 0.5D;
            level.sendParticles(BOUNDARY, x, y, z, 1, 0, 0, 0, 0);
        }
    }

    private static void pillar(ServerLevel level, int x, int y1, int z, int y2) {
        int height = Math.max(y2 - y1, 1);
        int steps = height;
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double y = y1 + (y2 - y1) * t + 0.1D;
            level.sendParticles(BOUNDARY, x + 0.5D, y, z + 0.5D, 1, 0, 0, 0, 0);
        }
    }
}
