package qingjiang.railway;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** 调度室本地频道：同维度附近司机 / 调度员可见，消息按角色区分并持久化到本地配置文件。 */
public final class RailwayDispatch {
    private static final int RADIUS = 64;
    private static final int MAX_HISTORY = 30;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final List<Message> MESSAGES = new ArrayList<>();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static Path file;

    private RailwayDispatch() {}

    public record Message(String time, String sender, String role, String text) {}

    public static List<Message> history() {
        return List.copyOf(MESSAGES);
    }

    /** 服务端启动时加载历史消息；重复调用安全。 */
    public static synchronized void init(Path configDir) {
        file = configDir.resolve("dispatch_chat.json");
        if (!Files.isRegularFile(file)) return;
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonObject root = GSON.fromJson(r, JsonObject.class);
            if (root == null || !root.has("messages")) return;
            JsonArray arr = root.getAsJsonArray("messages");
            MESSAGES.clear();
            for (int i = 0; i < arr.size() && MESSAGES.size() < MAX_HISTORY; i++) {
                JsonObject m = arr.get(i).getAsJsonObject();
                MESSAGES.add(new Message(
                        str(m, "time"), str(m, "sender"), str(m, "role"), str(m, "text")));
            }
        } catch (IOException | JsonSyntaxException e) {
            RailwayAddon.LOGGER.warn("[dispatch] 调度聊天记录读取失败: {}", e.toString());
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static String roleOf(ServerPlayer player) {
        if (player.hasPermissions(2)) return "调度员";
        return "工作人员";
    }

    public static void broadcast(ServerPlayer sender, String text) {
        String safeText = text == null ? "" : text.trim();
        if (safeText.isEmpty()) return;
        String time = LocalTime.now().format(TIME);
        String role = roleOf(sender);
        String name = sender.getGameProfile().getName();
        Message message = new Message(time, name, role, safeText);
        synchronized (RailwayDispatch.class) {
            MESSAGES.add(message);
            if (MESSAGES.size() > MAX_HISTORY) MESSAGES.remove(0);
            save();
        }

        Vec3 origin = sender.position();
        Component component = Component.literal("[调度·" + role + "] " + name + "：" + safeText)
                .withStyle(roleColor(role));
        for (ServerPlayer player : sender.server.getPlayerList().getPlayers()) {
            if (player.level() != sender.level()) continue;
            if (player.position().distanceTo(origin) <= RADIUS || player.hasPermissions(2)) {
                player.displayClientMessage(component, false);
            }
        }
    }

    private static ChatFormatting roleColor(String role) {
        return switch (role) {
            case "调度员" -> ChatFormatting.GOLD;
            case "司机" -> ChatFormatting.GREEN;
            default -> ChatFormatting.AQUA;
        };
    }

    private static synchronized void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            JsonArray arr = new JsonArray();
            for (Message m : MESSAGES) {
                JsonObject o = new JsonObject();
                o.addProperty("time", m.time());
                o.addProperty("sender", m.sender());
                o.addProperty("role", m.role());
                o.addProperty("text", m.text());
                arr.add(o);
            }
            JsonObject root = new JsonObject();
            root.add("messages", arr);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(root, w);
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            RailwayAddon.LOGGER.warn("[dispatch] 调度聊天记录保存失败: {}", e.toString());
        }
    }
}
