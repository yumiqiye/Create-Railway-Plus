package qingjiang.railway;

import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLPaths;

import java.awt.Desktop;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 启动模组 Jar 内捆绑的 Node 票务后端与后台静态服务。
 * 这不是 Java 重写后端：业务逻辑仍由 Node 脚本执行；脚本、静态页和后台产物随 Jar 解压，
 * Node 生产依赖首次启动时在配置目录自动安装，不打进 Jar。
 */
public final class EmbeddedWebService {

    /** 内嵌票务服务状态，用于在游戏内向玩家提示故障原因。 */
    public enum ServiceStatus {
        OK, NOT_EMBEDDED, NODE_MISSING, DEPS_FAILED, LAUNCH_FAILED
    }

    private static final String NODE_SITE = "https://nodejs.org/";

    private static Process ticketProcess;
    private static Process adminProcess;
    private static boolean started;

    private static volatile ServiceStatus status = ServiceStatus.OK;
    private static volatile String lastError = "";
    /** 已收到故障提示的玩家，避免每轮重复刷屏。 */
    private static final Set<UUID> notified = ConcurrentHashMap.newKeySet();

    private EmbeddedWebService() {}

    public static ServiceStatus status() { return status; }

    public static String lastError() { return lastError; }

    public static synchronized void startIfEnabled() {
        if (started) return;
        notified.clear();
        if (!RailwayConfig.embedWeb()) {
            status = ServiceStatus.NOT_EMBEDDED;
            return;
        }
        try {
            if (!detectNode()) {
                status = ServiceStatus.NODE_MISSING;
                lastError = "未检测到 Node.js，已在浏览器打开官网；请安装 LTS 版本后重启游戏";
                openBrowser(NODE_SITE);
                RailwayAddon.LOGGER.error("[railway-plus] {}", lastError);
                return;
            }

            Path root = FMLPaths.CONFIGDIR.get().resolve("railway_plus/web");
            Path embedded = root.resolve("embedded");
            Files.createDirectories(root.resolve("data"));
            extractBundle(embedded);
            writeConfig(embedded);
            try {
                ensureDependencies(embedded);
            } catch (Exception depErr) {
                status = ServiceStatus.DEPS_FAILED;
                lastError = "票务依赖下载/安装失败（网络或 npm 源问题）：" + depErr.getMessage();
                RailwayAddon.LOGGER.error("[railway-plus] 依赖安装失败", depErr);
                stop();
                return;
            }

            int ticketPort = RailwayConfig.ticketPort();
            int adminPort = RailwayConfig.adminPort();
            Map<String, String> env = environment(root, ticketPort, adminPort);

            ticketProcess = launch(embedded, Path.of("ticket", "server.js"), env);
            if (!waitHealthy("http://127.0.0.1:" + ticketPort + "/health", 5000L)) {
                throw new IllegalStateException("内嵌票务后端健康检查超时");
            }
            adminProcess = launch(embedded, Path.of("admin-server.js"), env);
            started = true;
            status = ServiceStatus.OK;
            RailwayAddon.LOGGER.info("[railway-plus] 内嵌网页服务已启动：ticket={}, admin={}", ticketPort, adminPort);
        } catch (Exception e) {
            if (status != ServiceStatus.DEPS_FAILED) {
                status = ServiceStatus.LAUNCH_FAILED;
                lastError = "内嵌票务后端启动失败：" + e.getMessage();
            }
            RailwayAddon.LOGGER.error("[railway-plus] 内嵌网页服务启动失败，将回退到配置的外部地址", e);
            stop();
        }
    }

    /** 检测本机 Node 是否可用：执行 node --version，2 秒内退出码 0 视为可用。 */
    private static boolean detectNode() {
        String cmd = RailwayConfig.nodeCommand();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd, "--version");
            pb.redirectErrorStream(true);
            p = pb.start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            String version = new String(out, StandardCharsets.UTF_8);
            return p.exitValue() == 0 && version.matches(".*v?\\d+\\.\\d+.*");
        } catch (Throwable t) {
            RailwayAddon.LOGGER.warn("[railway-plus] Node 检测异常：{}", t.toString());
            return false;
        } finally {
            if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }

    /** 用系统默认浏览器打开指定网址；无头/Desktop 不可用时按系统降级调用。 */
    private static void openBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
                return;
            }
        } catch (Throwable ignored) {
            // 继续走系统命令降级。
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                new ProcessBuilder("cmd", "/c", "start", "", url).start();
            } else if (os.contains("mac")) {
                new ProcessBuilder("open", url).start();
            } else {
                new ProcessBuilder("xdg-open", url).start();
            }
        } catch (Throwable t) {
            RailwayAddon.LOGGER.warn("[railway-plus] 无法自动打开浏览器：{}", t.toString());
        }
    }

    /** 服务端 tick 调用：内嵌服务异常时，向在线玩家推送一次明确提示。 */
    public static void notifyPlayers(MinecraftServer server) {
        if (server == null) return;
        if (status == ServiceStatus.OK || status == ServiceStatus.NOT_EMBEDDED) return;
        ChatFormatting color = status == ServiceStatus.NODE_MISSING ? ChatFormatting.YELLOW : ChatFormatting.RED;
        Component comp = Component.literal("[铁路增强] " + lastError).withStyle(color);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (notified.add(player.getUUID())) {
                player.displayClientMessage(comp, false);
            }
        }
    }

    public static synchronized void stop() {
        destroy(adminProcess);
        adminProcess = null;
        destroy(ticketProcess);
        ticketProcess = null;
        started = false;
    }

    private static void extractBundle(Path embedded) throws IOException {
        clearDirectory(embedded);
        Files.createDirectories(embedded);
        try (InputStream bundle = EmbeddedWebService.class.getResourceAsStream("/embedded/embedded.zip")) {
            if (bundle == null) throw new IOException("Jar 内未找到 embedded/embedded.zip");
            try (ZipInputStream zip = new ZipInputStream(bundle, StandardCharsets.UTF_8)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    Path target = embedded.resolve(entry.getName()).normalize();
                    if (!target.startsWith(embedded.normalize())) {
                        throw new IOException("内嵌压缩包包含越界路径：" + entry.getName());
                    }
                    if (entry.isDirectory()) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        }
    }

    private static void writeConfig(Path embedded) throws IOException {
        int ticketPort = RailwayConfig.ticketPort();
        int adminPort = RailwayConfig.adminPort();
        String config = "[ticket]\nport = " + ticketPort + "\n\n"
                + "[admin]\nport = " + adminPort + "\n\n"
                + "[shared]\nqr_secret = \"" + RailwayConfig.adminToken() + "\"\n";
        Files.writeString(embedded.resolve("config.toml"), config, StandardCharsets.UTF_8);
    }

    private static Map<String, String> environment(Path root, int ticketPort, int adminPort) {
        Map<String, String> env = new HashMap<>();
        env.put("QJ_ROOT_DIR", root.resolve("embedded").toAbsolutePath().toString());
        env.put("QJ_CONFIG_DIR", root.resolve("embedded").toAbsolutePath().toString());
        env.put("QJ_DATA_DIR", root.resolve("data").toAbsolutePath().toString());
        env.put("PORT", String.valueOf(ticketPort));
        env.put("ADMIN_PORT", String.valueOf(adminPort));
        env.put("TICKET_PORT", String.valueOf(ticketPort));
        env.put("NODE_PATH", root.resolve("embedded").resolve("ticket").resolve("node_modules").toAbsolutePath().toString());
        return env;
    }

    private static Process launch(Path embedded, Path script, Map<String, String> env) throws IOException {
        Path scriptPath = embedded.resolve(script);
        if (!Files.isRegularFile(scriptPath)) throw new IOException("内嵌脚本不存在：" + script);

        ProcessBuilder builder = new ProcessBuilder(RailwayConfig.nodeCommand(), scriptPath.toAbsolutePath().toString());
        builder.directory(embedded.toFile());
        builder.inheritIO();
        builder.environment().putAll(env);
        return builder.start();
    }

    private static boolean waitHealthy(String url, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(300);
                connection.setReadTimeout(300);
                connection.connect();
                int status = connection.getResponseCode();
                if (status >= 200 && status < 300) return true;
            } catch (Exception ignored) {
                // 后端仍在启动，继续轮询。
            } finally {
                if (connection != null) connection.disconnect();
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    private static void ensureDependencies(Path embedded) throws IOException, InterruptedException {
        Path ticketDir = embedded.resolve("ticket");
        Path nodeModules = ticketDir.resolve("node_modules");
        boolean installed = Files.isDirectory(nodeModules) && Files.isDirectory(nodeModules.resolve("qrcode"));
        if (!installed) {
            runNpm(ticketDir, List.of("install", "--omit=dev", "--no-audit", "--no-fund"));
        }
        runNpm(ticketDir, List.of("prune", "--omit=dev", "--no-audit", "--no-fund"));
    }

    private static void runNpm(Path ticketDir, List<String> args) throws IOException, InterruptedException {
        List<String> command = new java.util.ArrayList<>();
        command.add(npmCommand());
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(ticketDir.toFile());
        builder.inheritIO();
        builder.environment().put("npm_config_audit", "false");
        builder.environment().put("npm_config_fund", "false");
        Process process = builder.start();
        int exitCode = process.waitFor();
        if (exitCode != 0) throw new IOException("npm 命令失败，退出码 " + exitCode + "：" + String.join(" ", args));
    }

    private static String npmCommand() {
        boolean windows = System.getProperty("os.name", "").toLowerCase().startsWith("windows");
        String npm = windows ? "npm.cmd" : "npm";
        String nodeCommand = RailwayConfig.nodeCommand();
        if (!nodeCommand.equals("node") && !nodeCommand.equals("node.exe")) {
            Path sibling = Path.of(nodeCommand).resolveSibling(windows ? "npm.cmd" : "npm");
            if (Files.exists(sibling)) npm = sibling.toString();
        }
        return npm;
    }

    private static void destroy(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroy();
        try {
            if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private static void clearDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) return;
        Path preserved = directory.resolve(Path.of("ticket", "node_modules"));
        try (var stream = Files.walk(directory)) {
            stream.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                if (path.startsWith(preserved)) return;
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 保留占用文件并交给后续覆盖写入处理。
                }
            });
        }
    }
}
