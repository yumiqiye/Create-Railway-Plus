package qingjiang.railway.dispatch;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 把调度事件推送给在线管理员（OP 权限≥2）的游戏内聊天栏。
 * 人工操作用金色、自动调度用绿色、失败/异常告警用红色，前缀带【调度·…】标签。
 * 相同内容在短时间内只推一次，避免调度周期把同一条消息反复刷上聊天栏（网页台账仍照常留档）。
 */
public final class DispatchAnnouncer {

    private DispatchAnnouncer() {}

    /** 聊天去重窗口：同一条消息在该时长内不重复上聊天栏（毫秒）。 */
    private static final long CHAT_DEDUP_MS = 120_000L;
    private static final Map<String, Long> recentChat = new ConcurrentHashMap<>();

    /** 切换存档 / 退服时清空聊天去重记录。 */
    public static void clear() {
        recentChat.clear();
    }

    public static void announce(MinecraftServer server, DispatchEvent event) {
        if (server == null || event == null || event.text() == null || event.text().isEmpty()) return;
        if (DispatchService.CONFIG != null && !DispatchService.CONFIG.adminNotify) return;

        String dedupKey = (event.alert() ? "alert" : event.manual() ? "manual" : "auto") + "|" + event.text();
        long now = System.currentTimeMillis();
        recentChat.entrySet().removeIf(entry -> now - entry.getValue() > CHAT_DEDUP_MS);
        Long last = recentChat.get(dedupKey);
        if (last != null && now - last < CHAT_DEDUP_MS) return;
        recentChat.put(dedupKey, now);

        final ChatFormatting color;
        final String tag;
        if (event.alert()) {
            color = ChatFormatting.RED;
            tag = "调度·告警";
        } else if (event.manual()) {
            color = ChatFormatting.GOLD;
            tag = "调度·人工";
        } else {
            color = ChatFormatting.GREEN;
            tag = "调度·自动";
        }

        Component message = Component.empty()
                .append(Component.literal("[" + tag + "]").withStyle(color))
                .append(Component.literal(event.text()).withStyle(ChatFormatting.WHITE));

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            try {
                if (!player.hasPermissions(2)) continue;
                player.displayClientMessage(message, false);
            } catch (Throwable ignored) {
                // 单个玩家推送失败不影响其他人。
            }
        }
    }
}
