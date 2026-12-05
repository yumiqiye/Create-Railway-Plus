package qingjiang.railway.dispatch;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 调度台账：内存记录调度事件流、车次行程早晚点、车底周转历史。
 * 仅服务端线程写入，网页线程只读快照 JSON；重启后清空（不做磁盘持久化）。
 */
public final class DispatchLedger {

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    /** 事件流最大保留条数。 */
    private static final int MAX_EVENTS = 300;
    /** 车底周转历史每辆车底最大保留段数。 */
    private static final int MAX_LEGS_PER_TRAIN = 40;

    /** 事件流：时间、文本、类别（manual/auto/alert）。 */
    private final Deque<JsonObject> events = new LinkedList<>();

    /** 车次行程记录：trainNo -> 行程。 */
    private final Map<String, Trip> trips = new LinkedHashMap<>();

    /** 车底周转历史：trainId -> 担当段列表。 */
    private final Map<String, List<Leg>> rolling = new LinkedHashMap<>();

    /** 当前在担当的车底：trainId -> 未闭合段。 */
    private final Map<String, Leg> activeLeg = new ConcurrentHashMap<>();

    // ---------------- 事件流 ----------------

    public void recordEvent(String kind, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("time", CLOCK.format(Instant.now()));
        o.addProperty("kind", kind == null ? "auto" : kind);
        o.addProperty("text", text == null ? "" : text);
        synchronized (events) {
            events.addLast(o);
            while (events.size() > MAX_EVENTS) events.removeFirst();
        }
    }

    public JsonArray eventsJson() {
        JsonArray out = new JsonArray();
        synchronized (events) {
            for (JsonObject e : events) out.add(e.deepCopy());
        }
        return out;
    }

    // ---------------- 车次行程（早晚点） ----------------

    public void recordDeparture(String trainNo, String plannedDep) {
        if (trainNo == null || trainNo.isEmpty()) return;
        Trip t = trips.computeIfAbsent(trainNo, k -> new Trip());
        t.trainNo = trainNo;
        t.plannedDep = plannedDep == null ? "" : plannedDep;
        t.actualDep = System.currentTimeMillis();
    }

    public void recordArrival(String trainNo, String plannedArr) {
        if (trainNo == null || trainNo.isEmpty()) return;
        Trip t = trips.computeIfAbsent(trainNo, k -> new Trip());
        t.trainNo = trainNo;
        t.plannedArr = plannedArr == null ? "" : plannedArr;
        t.actualArr = System.currentTimeMillis();
    }

    public JsonArray tripsJson() {
        JsonArray out = new JsonArray();
        for (Trip t : trips.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("trainNo", t.trainNo);
            o.addProperty("plannedDep", t.plannedDep);
            o.addProperty("plannedArr", t.plannedArr);
            o.addProperty("actualDep", t.actualDep <= 0 ? "" : CLOCK.format(Instant.ofEpochMilli(t.actualDep)));
            o.addProperty("actualArr", t.actualArr <= 0 ? "" : CLOCK.format(Instant.ofEpochMilli(t.actualArr)));
            long delay = delayMinutes(t);
            o.addProperty("delayMinutes", delay);
            o.addProperty("delayText", delayText(delay));
            out.add(o);
        }
        return out;
    }

    // ---------------- 车底周转 ----------------

    public void recordAssign(String trainId, String trainName, String trainNo, String from, String to) {
        if (trainId == null || trainId.isEmpty()) return;
        Leg leg = new Leg();
        leg.trainId = trainId;
        leg.trainName = trainName == null ? "" : trainName;
        leg.trainNo = trainNo == null ? "" : trainNo;
        leg.from = from == null ? "" : from;
        leg.to = to == null ? "" : to;
        leg.assignedAt = System.currentTimeMillis();
        activeLeg.put(trainId, leg);
    }

    public void recordRelease(String trainId) {
        if (trainId == null) return;
        Leg leg = activeLeg.remove(trainId);
        if (leg == null) return;
        leg.releasedAt = System.currentTimeMillis();
        List<Leg> list = rolling.computeIfAbsent(trainId, k -> new ArrayList<>());
        list.add(0, leg);
        while (list.size() > MAX_LEGS_PER_TRAIN) list.remove(list.size() - 1);
    }

    public JsonArray rollingJson() {
        JsonArray out = new JsonArray();
        for (Map.Entry<String, List<Leg>> e : rolling.entrySet()) {
            for (Leg leg : e.getValue()) out.add(legJson(leg));
        }
        Leg active = activeLeg.isEmpty() ? null : activeLeg.values().iterator().next();
        if (active != null) out.add(legJson(active));
        return out;
    }

    private JsonObject legJson(Leg leg) {
        JsonObject o = new JsonObject();
        o.addProperty("trainId", leg.trainId);
        o.addProperty("trainName", leg.trainName);
        o.addProperty("trainNo", leg.trainNo);
        o.addProperty("from", leg.from);
        o.addProperty("to", leg.to);
        o.addProperty("assignedAt", leg.assignedAt <= 0 ? "" : CLOCK.format(Instant.ofEpochMilli(leg.assignedAt)));
        o.addProperty("releasedAt", leg.releasedAt <= 0 ? "" : CLOCK.format(Instant.ofEpochMilli(leg.releasedAt)));
        long dur = leg.releasedAt > 0 ? leg.releasedAt - leg.assignedAt : System.currentTimeMillis() - leg.assignedAt;
        o.addProperty("durationMin", Math.max(0, Math.round(dur / 60_000.0)));
        o.addProperty("active", leg.releasedAt <= 0);
        return o;
    }

    // ---------------- 工具 ----------------

    private static long delayMinutes(Trip t) {
        if (t.actualArr <= 0) return 0;
        long planned = parseToday(t.plannedArr);
        if (planned < 0) return 0;
        return Math.round((t.actualArr - planned) / 60_000.0);
    }

    private static String delayText(long delay) {
        long abs = Math.abs(delay);
        if (abs < 1) return "准点";
        return delay > 0 ? "晚点 " + delay + " 分" : "早点 " + abs + " 分";
    }

    private static long parseToday(String hhmmss) {
        try {
            String[] p = hhmmss.split(":");
            int h = Integer.parseInt(p[0]);
            int m = p.length > 1 ? Integer.parseInt(p[1]) : 0;
            int s = p.length > 2 ? Integer.parseInt(p[2]) : 0;
            java.time.LocalDate today = Instant.now().atZone(ZoneId.systemDefault()).toLocalDate();
            return today.atTime(h, m, s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 切换存档 / 退服清空。 */
    public void reset() {
        events.clear();
        trips.clear();
        rolling.clear();
        activeLeg.clear();
    }

    private static final class Trip {
        String trainNo = "";
        String plannedDep = "";
        String plannedArr = "";
        long actualDep = 0;
        long actualArr = 0;
    }

    private static final class Leg {
        String trainId = "";
        String trainName = "";
        String trainNo = "";
        String from = "";
        String to = "";
        long assignedAt = 0;
        long releasedAt = 0;
    }
}
