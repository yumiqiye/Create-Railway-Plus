package qingjiang.railway;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** 游戏内检票环节向后端查询乘车人黑名单；后端不可达时容错放行，不阻断正常通行。 */
public final class BlacklistSync {
    private BlacklistSync() {}

    private static volatile JsonArray highspeedCache = new JsonArray();
    private static volatile JsonArray metroCache = new JsonArray();
    private static volatile long highspeedAt = 0;
    private static volatile long metroAt = 0;
    private static final long TTL_MILLIS = 60_000L;

    private static JsonArray rowsOf(String mode) {
        boolean metro = "metro".equals(mode);
        long now = System.currentTimeMillis();
        JsonArray cache = metro ? metroCache : highspeedCache;
        long at = metro ? metroAt : highspeedAt;
        if (now - at < TTL_MILLIS) return cache;
        try {
            JsonObject env = RailwayWeb.blockingGet("/railway/admin/blacklist?mode=" + mode, 3000);
            JsonObject data = RailwayWeb.data(env);
            JsonArray rows = data.has("rows") && data.get("rows").isJsonArray()
                    ? data.getAsJsonArray("rows") : new JsonArray();
            if (metro) { metroCache = rows; metroAt = now; } else { highspeedCache = rows; highspeedAt = now; }
            return rows;
        } catch (Exception e) {
            RailwayAddon.LOGGER.warn("黑名单查询失败（{}）：{}", mode, e.getMessage());
            return cache;
        }
    }

    /** 按证件号优先、姓名兜底匹配；已到期条目跳过。后端不可达时返回 false。 */
    public static boolean isBlocked(String mode, String name, String idNo) {
        String n = name == null ? "" : name.trim().toLowerCase();
        String id = idNo == null ? "" : idNo.trim().toLowerCase();
        if (n.isBlank() && id.isBlank()) return false;
        JsonArray rows = rowsOf(mode);
        long now = System.currentTimeMillis();
        for (JsonElement element : rows) {
            if (!element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            long until = RailwayWeb.i(row, "until", 0);
            if (until > 0 && until <= now) continue;
            String rid = RailwayWeb.str(row, "idNo", "").trim().toLowerCase();
            String rname = RailwayWeb.str(row, "name", "").trim().toLowerCase();
            boolean idHit = !id.isBlank() && rid.equals(id);
            boolean nameHit = !n.isBlank() && rname.equals(n);
            if (idHit || nameHit) return true;
        }
        return false;
    }
}
