package qingjiang.railway;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** 闸机通过状态与网页后台同步；进站允许重复刷入，检票 / 出站以本地票据标记为准。 */
public final class OrderGateSync {
    private OrderGateSync() {}

    /**
     * 身份证本地镜像票丢失时，按证件号/姓名向后端查一张已支付、未检票的订单，
     * 把票数据回写镜像到身份证，再交闸机校验。查不到或后端不可达时保持原状。
     * @return 是否成功补写了镜像票。
     */
    public static boolean tryMirrorFromBackend(ServerPlayer player, ItemStack card) {
        if (!TicketNbt.isIdCard(card) || TicketNbt.hasTicket(card)) return false;
        String idNo = TicketNbt.idCardNumber(card);
        String name = TicketNbt.idCardName(card);
        String keyword = !idNo.isBlank() ? idNo : name;
        if (keyword.isBlank()) return false;
        try {
            String url = "/railway/orders?keyword=" + URLEncoder.encode(keyword, StandardCharsets.UTF_8);
            JsonObject envelope = RailwayWeb.blockingGet(url, 4000);
            JsonObject data = RailwayWeb.data(envelope);
            JsonElement orders = data.get("orders");
            if (orders == null || !orders.isJsonArray()) return false;
            for (JsonElement element : orders.getAsJsonArray()) {
                if (!element.isJsonObject()) continue;
                JsonObject order = element.getAsJsonObject();
                if (!"paid".equals(RailwayWeb.str(order, "status", ""))) continue;
                if (RailwayWeb.b(order, "checkedIn", false)) continue;
                JsonObject passenger = matchPassenger(order, idNo, name);
                if (passenger == null) continue;
                String pName = RailwayWeb.str(passenger, "name", RailwayWeb.str(order, "passengerName", name));
                String pIdNo = RailwayWeb.str(passenger, "idNo", idNo);
                ItemStack paper = CrhCompat.newTicketStack();
                TicketNbt.writeTicket(paper, order, pName, pIdNo);
                TicketNbt.mirrorToCard(card, paper);
                return true;
            }
        } catch (Exception e) {
            RailwayAddon.LOGGER.warn("身份证兜底查票失败：{}", e.getMessage());
        }
        return false;
    }

    /** 在订单乘客里找证件号/姓名匹配且尚未检票的乘客；都不匹配时回退第一位未检票乘客。 */
    private static JsonObject matchPassenger(JsonObject order, String idNo, String name) {
        JsonArray passengers = order.has("passengers") && order.get("passengers").isJsonArray()
                ? order.getAsJsonArray("passengers") : new JsonArray();
        JsonObject fallback = null;
        for (JsonElement element : passengers) {
            if (!element.isJsonObject()) continue;
            JsonObject p = element.getAsJsonObject();
            if (RailwayWeb.b(p, "checkedIn", false)) continue;
            if (fallback == null) fallback = p;
            boolean idOk = idNo.isBlank() || RailwayWeb.str(p, "idNo", "").trim().equalsIgnoreCase(idNo.trim());
            boolean nameOk = name.isBlank() || RailwayWeb.str(p, "name", "").trim().equalsIgnoreCase(name.trim());
            if (idOk && nameOk) return p;
        }
        return fallback;
    }

    /** 进站成功后把检票状态回写网页后台。 */
    public static void markEntered(ItemStack stack, String passengerName, String mode) {
        String orderNo = TicketNbt.orderNumber(stack);
        if (orderNo == null || orderNo.isBlank()) return;
        JsonObject body = new JsonObject();
        body.addProperty("idNo", passengerIdNo(stack));
        body.addProperty("name", passengerName);
        body.addProperty("mode", mode);
        RailwayWeb.postAsync("/railway/orders/" + ManualService.enc(orderNo) + "/checkin", body,
                result -> {
                }, error -> RailwayAddon.LOGGER.warn("回写检票状态失败 {}：{}", orderNo, error));
    }

    public static String passengerName(ItemStack stack) {
        String name = TicketNbt.copy(stack).getCompound(TicketNbt.PASSENGER_INFO).getString("name");
        return name.isBlank() ? "" : name;
    }

    public static String passengerIdNo(ItemStack stack) {
        String idNo = TicketNbt.copy(stack).getCompound(TicketNbt.PASSENGER_INFO).getString("idNo");
        return idNo.isBlank() ? TicketNbt.idCardNumber(stack) : idNo;
    }
}
