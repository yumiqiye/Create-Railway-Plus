package qingjiang.railway;

import com.google.gson.JsonObject;
import qingjiang.railway.dispatch.DispatchBridge;

/** 购票/出票时根据 Create 世界里的空闲站台自动分配站台，并回写后台订单。 */
public final class PlatformAssign {
    private PlatformAssign() {}

    public static String platformOf(JsonObject order) {
        String v = RailwayWeb.str(order, "platform", "");
        if (!v.isBlank()) return v;
        JsonObject route = route(order);
        return route == null ? "" : RailwayWeb.str(route, "platform", "");
    }

    private static JsonObject route(JsonObject order) {
        if (order != null && order.has("route") && order.get("route").isJsonObject()) {
            return order.getAsJsonObject("route");
        }
        return null;
    }

    /** 订单尚未分配站台时，从出发站分组里挑一个空闲 Create 站台，写进订单并异步回写后台。返回站台名（空表示未分配）。 */
    public static String ensureAssigned(JsonObject order) {
        if (order == null) return "";
        String existing = platformOf(order);
        if (!existing.isBlank()) return existing;

        String station = RailwayWeb.str(order, "fromStationName", "");
        if (station.isBlank()) {
            JsonObject route = route(order);
            if (route != null) station = RailwayWeb.str(route, "fromStationName", "");
        }
        DispatchBridge.PlatformView p = DispatchBridge.idlePlatformForStation(station);
        if (p == null) return "";

        String label = (p.name == null || p.name.isBlank()) ? p.id : p.name;
        order.addProperty("platform", label);
        postWriteback(order, label);
        return label;
    }

    private static void postWriteback(JsonObject order, String platform) {
        String orderNo = RailwayWeb.str(order, "orderNo", "");
        if (orderNo.isBlank()) return;
        JsonObject body = new JsonObject();
        body.addProperty("platform", platform);
        body.addProperty("gate", RailwayWeb.str(order, "gate", ""));
        RailwayWeb.postAsync("/railway/orders/" + ManualService.enc(orderNo) + "/platform", body,
                r -> {
                }, e -> RailwayAddon.LOGGER.warn("[platform] 站台回写失败 {}：{}", orderNo, e));
    }
}
