package qingjiang.railway.dispatch;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import qingjiang.railway.RailwayAddon;
import qingjiang.railway.RailwayWeb;

import java.util.List;
import java.util.Map;

/**
 * 后台车次时刻表 -> Create 世界的桥接。
 * 后台车次号匹配 Create 列车名，后台车站名匹配 Create 站台分组/名称；
 * 缓存由调度器周期性异步刷新，不在服务端线程上阻塞 HTTP。
 */
public final class ScheduleBridge {

    public record Stop(String stationName, int dwellMin) {}

    public record BackendTrain(String trainNo, String fromStation, String toStation,
                               String departTime, List<Stop> stops) {}

    private static final long REFRESH_INTERVAL_MS = 30_000L;
    private static volatile JsonArray cached = new JsonArray();
    private static volatile long lastFetch = 0;

    private ScheduleBridge() {}

    public static void refreshAsync() {
        long now = System.currentTimeMillis();
        if (now - lastFetch < REFRESH_INTERVAL_MS) return;
        lastFetch = now;
        RailwayWeb.getAsync("/railway/trains", envelope -> {
            JsonElement r = envelope.get("result");
            if (r != null && r.isJsonArray()) cached = r.getAsJsonArray();
        }, e -> RailwayAddon.LOGGER.warn("[schedule] 拉取车次时刻表失败：{}", e));
    }

    public static List<BackendTrain> backendTrains() {
        List<BackendTrain> out = new java.util.ArrayList<>();
        for (JsonElement el : cached) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            List<Stop> stops = new java.util.ArrayList<>();
            JsonElement stopsEl = o.get("stops");
            if (stopsEl != null && stopsEl.isJsonArray()) {
                for (JsonElement se : stopsEl.getAsJsonArray()) {
                    if (!se.isJsonObject()) continue;
                    JsonObject so = se.getAsJsonObject();
                    int dwell = (int) Math.max(0, Math.min(120, RailwayWeb.i(so, "dwellMin", 0)));
                    stops.add(new Stop(RailwayWeb.str(so, "stationName", ""), dwell));
                }
            }
            out.add(new BackendTrain(
                    RailwayWeb.str(o, "trainNo", ""),
                    RailwayWeb.str(o, "fromStationName", ""),
                    RailwayWeb.str(o, "toStationName", ""),
                    RailwayWeb.str(o, "departTime", ""),
                    stops));
        }
        return out;
    }

    /** 后台车次号 -> Create 列车 UUID（按车次号匹配列车名，忽略大小写与空格）。 */
    public static String matchTrainId(BackendTrain bt, Map<String, DispatchBridge.TrainView> trainById) {
        String no = bt.trainNo() == null ? "" : bt.trainNo().trim();
        if (no.isEmpty()) return "";
        for (DispatchBridge.TrainView t : trainById.values()) {
            String name = t.name == null ? "" : t.name.trim();
            if (no.equalsIgnoreCase(name)) return t.id;
        }
        return "";
    }

    /** 后台车站名 -> Create 站台 id（优先分组名，其次站台名）。 */
    public static String matchPlatformId(String stationName, Map<String, DispatchBridge.PlatformView> platformById) {
        String name = stationName == null ? "" : stationName.trim();
        if (name.isEmpty()) return "";
        for (DispatchBridge.PlatformView p : platformById.values()) {
            if (name.equals(p.groupName) || name.equals(p.name)) return p.id;
        }
        return "";
    }
}
