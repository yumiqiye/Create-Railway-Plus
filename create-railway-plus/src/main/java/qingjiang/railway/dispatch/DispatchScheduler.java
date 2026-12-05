package qingjiang.railway.dispatch;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
    /** 兜底分配：车次号 -> 担当列车 trainId。 */
    private final Map<String, String> assignedTrain = new ConcurrentHashMap<>();
    /** 兜底分配反查：trainId -> 车次号，避免一辆车同时担两班。 */
    private final Map<String, String> assignedToTrain = new ConcurrentHashMap<>();
    /** 已播报过“到达起点站”的列车，避免每个周期重复推送。 */
    private final Set<String> announcedStart = ConcurrentHashMap.newKeySet();
    /** 已播报过“终到回池”的列车。 */
    private final Set<String> announcedEnd = ConcurrentHashMap.newKeySet();
    /** 已播报过“到达中间站”的列车+站序，key = trainId#stopIndex。 */
    private final Set<String> announcedDwell = ConcurrentHashMap.newKeySet();
    /** 已播报过“复用/选用车底调往起点站”的条目，key = 车次号#站台id，避免每个周期重复刷屏。 */
    private final Set<String> announcedReuse = ConcurrentHashMap.newKeySet();
    private int tick;

    public void tick(MinecraftServer server, DispatchConfig cfg, Consumer<String> log,
                     Consumer<DispatchEvent> events) {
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
                        trainById, platformById, now, log, events, true);
            }
        }

        // ② 后台车次时刻表派生：按经停站顺序逐站派车，中间站停留停车分钟后再发下一站
        ScheduleBridge.refreshAsync();
        List<ScheduleBridge.BackendTrain> backend = ScheduleBridge.backendTrains();
        if (backend.isEmpty()) {
            String msg = "[后台车次] 暂未拉取到车次时刻表（检查票务后端 3000 与内部访问密钥）";
            logOnce("backend|empty", log, msg);
            events.accept(DispatchEvent.alert(msg));
        }

        // 先收集人工命名绑定（列车名=车次号）的列车；兜底选车底时排除这些已占用车。
        Set<String> namedBound = new HashSet<>();
        for (ScheduleBridge.BackendTrain bt : backend) {
            String nid = ScheduleBridge.matchTrainId(bt, trainById);
            if (!nid.isEmpty()) namedBound.add(nid);
        }

        // 回收后端已不在时刻表中的车次兜底绑定，避免车底被幽灵占用、新车次无车可派。
        if (!backend.isEmpty()) {
            Set<String> currentNos = new HashSet<>();
            for (ScheduleBridge.BackendTrain bt : backend) {
                String no = bt.trainNo() == null ? "" : bt.trainNo().trim();
                if (!no.isEmpty()) currentNos.add(no);
            }
            for (String no : new ArrayList<>(assignedTrain.keySet())) {
                if (!currentNos.contains(no)) {
                    releaseAssignment(no);
                    String msg = "车次 " + no + " 已不在时刻表，释放担当车底";
                    logOnce("released|" + no, log, "[兜底车底] " + msg);
                    events.accept(DispatchEvent.auto(msg));
                }
            }
        }

        for (ScheduleBridge.BackendTrain bt : backend) {
            String trainId = ScheduleBridge.matchTrainId(bt, trainById);
            boolean manualBound = !trainId.isEmpty();
            List<DispatchBridge.PlatformView> starts = firstPlatforms(bt, platformById);
            if (!manualBound) {
                trainId = ensureAssigned(bt, trainById, platformById, starts, namedBound,
                        cfg.assignLeadMin, now, log, events);
                if (trainId.isEmpty()) continue;
            }
            DispatchBridge.TrainView t = trainById.get(trainId);
            if (t == null || t.derailed) continue;

            // 兜底车底：尚未到达起点站候选站台时，本轮只负责把它调过去，不提前派发后续区段。
            if (!manualBound && !arrivedAtPlatform(t, starts)) continue;
            if (!manualBound && announcedStart.add(trainId)) {
                events.accept(DispatchEvent.auto(t.name + " 已到达起点站 " + t.stationName));
            }

            List<ScheduleBridge.Stop> stops = bt.stops();
            boolean multiStop = stops != null && stops.size() >= 2;
            List<String> pids = new ArrayList<>();
            if (multiStop) {
                for (ScheduleBridge.Stop s : stops) {
                    pids.add(ScheduleBridge.matchPlatformId(s.stationName(), platformById, bt.platform()));
                }
                if (pids.stream().anyMatch(String::isEmpty)) multiStop = false; // 有站台未匹配，回退终到派车
            }

            List<DispatchBridge.PlatformView> ends = ScheduleBridge.platformsForStation(
                    bt.toStation(), platformById, bt.platform());
            // 兜底车底到达终到站后释放回车底池。
            if (!manualBound && arrivedAtPlatform(t, ends)) {
                if (announcedEnd.add(trainId)) {
                    events.accept(DispatchEvent.auto(bt.trainNo() + " 终到 " + t.stationName
                            + "，车底 " + t.name + " 回池"));
                }
                DispatchService.LEDGER.recordArrival(bt.trainNo(), "");
                releaseAssignment(bt.trainNo());
            }

            if (!multiStop) {
                firePlannedCandidates(trainId, ends, bt.departTime(), "后台车次",
                        trainById, platformById, now, log, events, true);
                continue;
            }

            int current = currentStopIndex(t, pids);
            trackDwell(trainId, t, current, stops, pids, now);
            if (current > 0 && current < stops.size() - 1 && announcedDwell.add(trainId + "#" + current)) {
                events.accept(DispatchEvent.auto(t.name + " 到达中间站 " + t.stationName + "，停留 "
                        + stops.get(current).dwellMin() + " 分钟"));
            }
            int next = current + 1;
            if (next >= pids.size()) continue; // 已到终到站
            Long until = dwellUntil.get(trainId);
            if (until != null && now < until) continue; // 仍在中间站停留
            // 首段按发车时刻放行；后续区段靠停留时间门控，不再用墙钟时刻拦截
            String time = current == 0 ? bt.departTime() : "";
            if (next == pids.size() - 1) {
                // 下一为终到站：规划失败时自动改走同站其他候选站台
                firePlannedCandidates(trainId, ends, time, "后台车次(经停)",
                        trainById, platformById, now, log, events, current == 0);
            } else {
                firePlanned(trainId, pids.get(next), time, "后台车次(经停)",
                        trainById, platformById, now, log, events, current == 0);
            }
        }
    }

    /** 列车当前所在站台是否落在候选站台列表内（已到达才计入，正在调往不计）。 */
    private static boolean arrivedAtPlatform(DispatchBridge.TrainView t, List<DispatchBridge.PlatformView> ps) {
        if (t == null || ps == null || ps.isEmpty()) return false;
        for (DispatchBridge.PlatformView p : ps) {
            if (p.id.equals(t.stationId)) return true;
        }
        return false;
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

    /**
     * 未被人工命名绑定的车次，从空闲车底池兜底选一辆担当：
     * 无客、无在途目的地、同维度；按距离起点站最近排序。提前 leadMin 分钟调入起点站。
     * 双层回退：车底 × 起点站台；某车底/某站台规划不通时自动尝试下一个，全部失败才放弃，
     * 且不在成功前预绑定，避免车底被一次失败永久卡死。
     */
    private String ensureAssigned(ScheduleBridge.BackendTrain bt,
            Map<String, DispatchBridge.TrainView> trainById,
            Map<String, DispatchBridge.PlatformView> platformById,
            List<DispatchBridge.PlatformView> starts,
            Set<String> namedBound, int leadMin, long now, Consumer<String> log,
            Consumer<DispatchEvent> events) {
        String no = bt.trainNo() == null ? "" : bt.trainNo().trim();
        if (no.isEmpty()) return "";

        String existing = assignedTrain.get(no);
        if (existing != null) {
            DispatchBridge.TrainView et = trainById.get(existing);
            if (et != null && !et.derailed) {
                if (DispatchBridge.isManualLocked(existing)) return existing; // 人工接管，自动不干预
                if (arrivedAtPlatform(et, starts)) return existing;
                // 既有担当车尚未到起点站：再尝试候选站台；仍失败则释放纳入重选。
                for (DispatchBridge.PlatformView p : starts) {
                    JsonObject r = DispatchBridge.setDestination(existing, p.id);
                    if (r != null && r.has("ok") && r.get("ok").getAsBoolean()) {
                        String detail = assignDetail(bt, et, p, "复用");
                        if (announcedReuse.add(no + "#" + p.id)) {
                            log.accept("[兜底车底] " + detail);
                            events.accept(DispatchEvent.auto(detail));
                        }
                        return existing;
                    }
                }
            }
            releaseAssignment(no); // 原担当车已不在/脱轨/调不到，清绑定重选
        }

        long planned = plannedMillisToday(bt.departTime(), now);
        if (planned < 0) {
            String msg = no + " 时刻无法解析：'" + bt.departTime() + "'";
            logOnce(no + "|time", log, "[兜底车底] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return "";
        }
        if (leadMin > 0 && now < planned - leadMin * 60_000L) return ""; // 未到提前调车窗口

        if (starts.isEmpty()) {
            String msg = no + " 起点站「" + bt.fromStation()
                    + "」未匹配到 Create 站台（核对后台车站名与站台分组/方块名一致）";
            logOnce(no + "|start", log, "[兜底车底] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return "";
        }
        DispatchBridge.PlatformView start0 = starts.get(0);

        int used = 0, onboard = 0, wrongDim = 0, enRoute = 0;
        List<DispatchBridge.TrainView> candidates = new ArrayList<>();
        for (DispatchBridge.TrainView t : trainById.values()) {
            if (t.id == null || t.id.isEmpty()) continue;
            if (namedBound.contains(t.id) || assignedToTrain.containsKey(t.id)) { used++; continue; }
            if (DispatchBridge.isManualLocked(t.id)) { used++; continue; }
            if (t.derailed) { used++; continue; }
            if (t.passengers != 0) { onboard++; continue; } // 有客不参与
            if (!start0.dimension.equals(t.dimension)) { wrongDim++; continue; }
            // 目的地已就是当前所在站（到站待命）视为空闲；仍在途（目的地≠当前站）才排除。
            boolean idle = t.nextStationId == null || t.nextStationId.isEmpty()
                    || (t.stationId != null && !t.stationId.isEmpty() && t.stationId.equals(t.nextStationId));
            if (!idle) { enRoute++; continue; }
            candidates.add(t);
        }
        if (candidates.isEmpty()) {
            String msg = no + " 暂无空闲可用车底（总车 " + trainById.size()
                    + "｜已占用/脱轨 " + used + "｜有客 " + onboard + "｜不同维度 " + wrongDim
                    + "｜在途 " + enRoute + "）";
            logOnce(no + "|pool", log, "[兜底车底] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return "";
        }
        candidates.sort(Comparator.comparingDouble(t -> distance(t, start0)));

        String lastReason = "未知原因";
        DispatchBridge.TrainView picked = null;
        DispatchBridge.PlatformView pickedP = null;
        for (DispatchBridge.TrainView t : candidates) {
            for (DispatchBridge.PlatformView p : starts) {
                JsonObject r = DispatchBridge.setDestination(t.id, p.id);
                boolean ok = r != null && r.has("ok") && r.get("ok").getAsBoolean();
                if (ok) { picked = t; pickedP = p; break; }
                lastReason = r != null && r.has("message") ? r.get("message").getAsString() : lastReason;
            }
            if (picked != null) break;
        }
        if (picked == null) {
            String msg = no + " 选车/调站失败（候选车底 " + candidates.size()
                    + "｜候选站台 " + starts.size() + "）：" + lastReason;
            logOnce(no + "|assign", log, "[兜底车底] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return "";
        }

        assignedTrain.put(no, picked.id);
        assignedToTrain.put(picked.id, no);
        DispatchService.LEDGER.recordAssign(picked.id, picked.name, no, bt.fromStation(), bt.toStation());
        String detail = assignDetail(bt, picked, pickedP, "选用");
        announcedReuse.add(no + "#" + pickedP.id);
        log.accept("[兜底车底] " + detail);
        events.accept(DispatchEvent.auto(detail));
        return picked.id;
    }

    /** 车次始发候选站台：优先经停站第一站，缺失回退后台出发站。 */
    private static List<DispatchBridge.PlatformView> firstPlatforms(ScheduleBridge.BackendTrain bt,
            Map<String, DispatchBridge.PlatformView> platformById) {
        List<ScheduleBridge.Stop> stops = bt.stops();
        if (stops != null && !stops.isEmpty()) {
            List<DispatchBridge.PlatformView> list = ScheduleBridge.platformsForStation(
                    stops.get(0).stationName(), platformById, bt.platform());
            if (!list.isEmpty()) return list;
        }
        return ScheduleBridge.platformsForStation(bt.fromStation(), platformById, bt.platform());
    }

    /** 拼接选/调车底事件的详细文案：车次、区间、发车时刻、车底、目标站台与车底当前位置/距离。 */
    private static String assignDetail(ScheduleBridge.BackendTrain bt, DispatchBridge.TrainView t,
                                       DispatchBridge.PlatformView p, String verb) {
        StringBuilder sb = new StringBuilder();
        String no = bt.trainNo() == null ? "" : bt.trainNo().trim();
        sb.append(no);
        String from = bt.fromStation() == null ? "" : bt.fromStation().trim();
        String to = bt.toStation() == null ? "" : bt.toStation().trim();
        if (!from.isEmpty() || !to.isEmpty()) {
            sb.append("（").append(from.isEmpty() ? "—" : from)
              .append(" → ").append(to.isEmpty() ? "—" : to).append("）");
        }
        if (bt.departTime() != null && !bt.departTime().isBlank()) {
            sb.append(" ").append(bt.departTime().trim()).append(" 发车");
        }
        sb.append(" ").append(verb).append("车底 ").append(t.name);
        sb.append("，调往起点站「").append(p.name).append("」");
        String here = t.stationName == null ? "" : t.stationName.trim();
        if (!here.isEmpty()) sb.append("；当前位于 ").append(here);
        if (t.distanceToDest >= 0) sb.append("，距目标约 ").append(Math.round(t.distanceToDest)).append(" 米");
        return sb.toString();
    }

    private static double distance(DispatchBridge.TrainView t, DispatchBridge.PlatformView p) {
        if (p == null) return Double.MAX_VALUE;
        double dx = t.x - p.x;
        double dy = t.y - p.y;
        double dz = t.z - p.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void releaseAssignment(String no) {
        String id = assignedTrain.remove(no);
        if (id != null) {
            assignedToTrain.remove(id);
            DispatchService.LEDGER.recordRelease(id);
        }
        announcedReuse.removeIf(key -> key.startsWith(no + "#"));
    }

    private void firePlanned(String trainId, String platformId, String time, String source,
                             Map<String, DispatchBridge.TrainView> trainById,
                             Map<String, DispatchBridge.PlatformView> platformById,
                             long now, Consumer<String> log, Consumer<DispatchEvent> events,
                             boolean gateByTime) {
        DispatchBridge.PlatformView single = platformById.get(platformId);
        if (single == null) {
            single = new DispatchBridge.PlatformView();
            single.id = platformId;
            single.name = platformId;
        }
        firePlannedCandidates(trainId, List.of(single), time, source, trainById, platformById, now, log, events, gateByTime);
    }

    /** 候选站台版本：规划/下发失败时自动改走同站其他候选站台，全部失败才记录调度失败。 */
    private void firePlannedCandidates(String trainId, List<DispatchBridge.PlatformView> targets,
                             String time, String source,
                             Map<String, DispatchBridge.TrainView> trainById,
                             Map<String, DispatchBridge.PlatformView> platformById,
                             long now, Consumer<String> log, Consumer<DispatchEvent> events,
                             boolean gateByTime) {
        DispatchBridge.TrainView t = trainById.get(trainId);
        if (t == null) {
            String msg = "时刻表未匹配到列车：" + shortId(trainId)
                    + "（调度台列车列表中暂无该列车，请确认车次名与列车名一致）";
            logOnce(trainId + "|", log, "[" + source + "] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return;
        }
        if (t.derailed) return;
        if (DispatchBridge.isManualLocked(trainId)) {
            logOnce(trainId + "|manual", log, "[" + source + "] 跳过自动调度：" + t.name + " 已被调度台人工接管");
            return;
        }
        if (targets == null || targets.isEmpty()) return;

        if (gateByTime) {
            long planned = plannedMillisToday(time, now);
            if (planned < 0 || now < planned) return;
        }

        String today = LocalDate.ofInstant(Instant.ofEpochMilli(now), ZoneId.systemDefault()).toString();
        String lastReason = "未知原因";
        DispatchBridge.PlatformView chosen = null;
        boolean alreadyThere = false;
        for (DispatchBridge.PlatformView p : targets) {
            String key = trainId + "|" + p.id + "|" + today;
            if (fired.contains(key)) { chosen = p; alreadyThere = true; break; }
            // 已经在该站台或目的地已是该站台，只标记不再重复下发
            if (p.id.equals(t.nextStationId) || p.id.equals(t.stationId)) {
                fired.add(key); chosen = p; alreadyThere = true; break;
            }
            JsonObject result = DispatchBridge.setDestination(trainId, p.id);
            boolean ok = result != null && result.has("ok") && result.get("ok").getAsBoolean();
            if (ok) { fired.add(key); chosen = p; break; }
            lastReason = result != null && result.has("message") ? result.get("message").getAsString() : lastReason;
        }

        if (chosen == null) {
            DispatchBridge.PlatformView p0 = targets.get(0);
            boolean knownPlatform = platformById.containsKey(p0.id);
            String reason = lastReason;
            if (!knownPlatform) reason = "调度台站台列表中未找到该站台；" + reason;
            String msg = "调度失败：" + t.name + " -> " + p0.name + "（" + reason + "）";
            logOnce(trainId + "|" + p0.id, log, "[" + source + "] " + msg);
            events.accept(DispatchEvent.alert(msg));
            return;
        }
        if (!alreadyThere) {
            log.accept("[" + source + "] 自动调度：" + t.name + " -> " + chosen.name);
            events.accept(DispatchEvent.auto(t.name + " -> " + chosen.name));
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
        assignedTrain.clear();
        assignedToTrain.clear();
        announcedStart.clear();
        announcedEnd.clear();
        announcedDwell.clear();
        announcedReuse.clear();
        tick = 0;
    }
}
