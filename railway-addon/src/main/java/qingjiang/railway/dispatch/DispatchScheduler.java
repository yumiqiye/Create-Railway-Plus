package qingjiang.railway.dispatch;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 时刻表自动调度：到点自动给列车改派下一站目的地。
 * 两路来源合并：① 调度台手动排点 cfg.timetable；② 后台车次时刻表经 ScheduleBridge 派生。
 * 与 Create 原生时刻表互不冲突；本调度器只负责“按计划时刻把列车派往下一站台”。
 */
public final class DispatchScheduler {

    /** 检查间隔（tick），20 tick = 1 秒。 */
    private static final int CHECK_INTERVAL = 100;

    private final Set<String> fired = ConcurrentHashMap.newKeySet();
    /** 已记录过失败/未匹配的条目，避免每个周期重复刷日志。 */
    private final Set<String> loggedFailures = ConcurrentHashMap.newKeySet();
    /** 列车在某中间站的到站时刻：key = trainId#stopIndex。 */
    private final Map<String, Long> dwellArrived = new ConcurrentHashMap<>();
    /** 列车在当前站停留到何时才允许派下一站：trainId -> epoch ms。 */
    private final Map<String, Long> dwellUntil = new ConcurrentHashMap<>();
    private int tick;

    public void tick(MinecraftServer server, DispatchConfig cfg, Consumer<String> log) {
        if (++tick % CHECK_INTERVAL != 0) return;

        long now = System.currentTimeMillis();

        List<DispatchBridge.TrainView> trains = DispatchBridge.collectTrains();
        Map<String, DispatchBridge.TrainView> trainById = new HashMap<>();
        for (DispatchBridge.TrainView t : trains) trainById.put(t.id, t);

        Map<String, DispatchBridge.PlatformView> platformById = new HashMap<>();
        for (DispatchBridge.PlatformView p : DispatchBridge.collectPlatforms()) platformById.put(p.id, p);

        // ① 调度台手动排点
        for (Map.Entry<String, Map<String, String>> entry : cfg.timetable.entrySet()) {
            String trainId = entry.getKey();
            for (Map.Entry<String, String> plan : entry.getValue().entrySet()) {
                firePlanned(trainId, plan.getKey(), plan.getValue(), "手动排点",
                        trainById, platformById, now, log, true);
            }
        }

        // ② 后台车次时刻表派生：按经停站顺序逐站派车，中间站停留停车分钟后再发下一站
        ScheduleBridge.refreshAsync();
        for (ScheduleBridge.BackendTrain bt : ScheduleBridge.backendTrains()) {
            String trainId = ScheduleBridge.matchTrainId(bt, trainById);
            if (trainId.isEmpty()) continue;
            DispatchBridge.TrainView t = trainById.get(trainId);
            if (t == null || t.derailed) continue;

            List<ScheduleBridge.Stop> stops = bt.stops();
            boolean multiStop = stops != null && stops.size() >= 2;
            List<String> pids = new java.util.ArrayList<>();
            if (multiStop) {
                for (ScheduleBridge.Stop s : stops) pids.add(ScheduleBridge.matchPlatformId(s.stationName(), platformById));
                if (pids.stream().anyMatch(String::isEmpty)) multiStop = false; // 有站台未匹配，回退终到派车
            }

            if (!multiStop) {
                String finalPid = ScheduleBridge.matchPlatformId(bt.toStation(), platformById);
                if (!finalPid.isEmpty()) {
                    firePlanned(trainId, finalPid, bt.departTime(), "后台车次",
                            trainById, platformById, now, log, true);
                }
                continue;
            }

            int current = currentStopIndex(t, pids);
            trackDwell(trainId, t, current, stops, pids, now);
            int next = current + 1;
            if (next >= pids.size()) continue; // 已到终到站
            Long until = dwellUntil.get(trainId);
            if (until != null && now < until) continue; // 仍在中间站停留
            // 首段按发车时刻放行；后续区段靠停留时间门控，不再用墙钟时刻拦截
            String time = current == 0 ? bt.departTime() : "";
            firePlanned(trainId, pids.get(next), time, "后台车次(经停)",
                    trainById, platformById, now, log, current == 0);
        }
    }

    /** 列车当前所在/即将前往的经停站下标；匹配不到时默认始发站 0。 */
    private static int currentStopIndex(DispatchBridge.TrainView t, List<String> pids) {
        String here = t.stationId != null && !t.stationId.isEmpty() ? t.stationId : t.nextStationId;
        if (here == null) return 0;
        for (int i = 0; i < pids.size(); i++) {
            if (here.equals(pids.get(i))) return i;
        }
        return 0;
    }

    /** 记录列车在中间站的到站时刻，并按停车分钟算出可发车时刻。 */
    private void trackDwell(String trainId, DispatchBridge.TrainView t, int current,
                            List<ScheduleBridge.Stop> stops, List<String> pids, long now) {
        if (current <= 0 || current >= stops.size() - 1) {
            dwellUntil.remove(trainId);
            return;
        }
        boolean present = pids.get(current).equals(t.stationId);
        if (!present) return;
        int dwell = stops.get(current).dwellMin();
        if (dwell <= 0) {
            dwellUntil.remove(trainId);
            return;
        }
        String arrivedKey = trainId + "#" + current;
        dwellArrived.putIfAbsent(arrivedKey, now);
        long arrived = dwellArrived.get(arrivedKey);
        dwellUntil.put(trainId, arrived + dwell * 60_000L);
    }

    private void firePlanned(String trainId, String platformId, String time, String source,
                             Map<String, DispatchBridge.TrainView> trainById,
                             Map<String, DispatchBridge.PlatformView> platformById,
                             long now, Consumer<String> log, boolean gateByTime) {
        DispatchBridge.TrainView t = trainById.get(trainId);
        if (t == null) {
            logOnce(trainId + "|", log, "[" + source + "] 时刻表未匹配到列车：" + shortId(trainId)
                    + "（调度台列车列表中暂无该列车，请确认车次名与列车名一致）");
            return;
        }
        if (t.derailed) return;

        String today = LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).toString();
        String key = trainId + "|" + platformId + "|" + today;
        if (fired.contains(key)) return;

        if (gateByTime) {
            long planned = plannedMillisToday(time, now);
            if (planned < 0 || now < planned) return;
        }

        // 已经在该站台或目的地已是该站台，只标记不再重复下发
        if (platformId.equals(t.nextStationId) || platformId.equals(t.stationId)) {
            fired.add(key);
            return;
        }

        boolean knownPlatform = platformById.containsKey(platformId);
        JsonObject result = DispatchBridge.setDestination(trainId, platformId);
        boolean ok = result != null && result.has("ok") && result.get("ok").getAsBoolean();
        if (ok) {
            fired.add(key);
            DispatchBridge.PlatformView p = platformById.get(platformId);
            String name = p != null ? p.name : platformId;
            log.accept("[" + source + "] 自动调度：" + t.name + " -> " + name);
        } else {
            String reason = result != null && result.has("message")
                    ? result.get("message").getAsString() : "未知原因";
            if (!knownPlatform) reason = "调度台站台列表中未找到该站台；" + reason;
            DispatchBridge.PlatformView p = platformById.get(platformId);
            String name = p != null ? p.name : platformId;
            logOnce(key, log, "[" + source + "] 调度失败：" + t.name + " -> " + name + "（" + reason + "）");
        }
    }

    private static String shortId(String id) {
        return id == null || id.length() <= 8 ? String.valueOf(id) : id.substring(0, 8);
    }

    private void logOnce(String key, Consumer<String> log, String message) {
        if (loggedFailures.add(key)) log.accept(message);
    }

    private static long plannedMillisToday(String hhmmss, long now) {
        try {
            String[] parts = hhmmss.split(":");
            int h = Integer.parseInt(parts[0]);
            int m = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            int s = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
            if (h < 0 || h > 23 || m < 0 || m > 59 || s < 0 || s > 59) return -1;
            LocalDate date = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate();
            return date.atTime(h, m, s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 切换存档 / 退服时清空当日触发记录。 */
    public void reset() {
        fired.clear();
        loggedFailures.clear();
        dwellArrived.clear();
        dwellUntil.clear();
        tick = 0;
    }
}
