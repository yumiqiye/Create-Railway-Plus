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
    /** 探测成功后解析到的 Node 可执行命令（绝对路径或 PATH 命令名）。 */
    private static volatile String resolvedNode;
    /** 已收到故障提示的玩家，避免每轮重复刷屏。 */
    private static final Set<UUID> notified = ConcurrentHashMap.newKeySet();

    private EmbeddedWebService() {}

    public static ServiceStatus status() { return status; }

    public static String lastError() { return lastError; }

    public static synchronized void startIfEnabled(int dispatchPort) {
        if (started) return;
        notified.clear();
        resolvedNode = null;
        if (!RailwayConfig.embedWeb()) {
            status = ServiceStatus.NOT_EMBEDDED;
            return;
        }
        try {
            String node = resolveNode();
            if (node == null) {
                status = ServiceStatus.NODE_MISSING;
                lastError = "未检测到 Node.js（若已安装，请完全关闭并重启启动器/游戏后再试）；已在浏览器打开官网，请安装 LTS 版本";
                openBrowser(NODE_SITE);
                RailwayAddon.LOGGER.error("[railway-plus] {}", lastError);
                return;
            }
            resolvedNode = node;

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
            Map<String, String> env = environment(root, ticketPort, adminPort, dispatchPort);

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

    /** 探测结果：是否可用、实际命令、版本/失败原因。 */
    private record Probe(boolean ok, String command, String detail) {}

    /**
     * 解析可用的 Node 命令：先按配置命令（PATH）探测，再回退常见安装目录的绝对路径。
     * 游戏/启动器在安装 Node 前启动时，进程环境块 PATH 可能未刷新，绝对路径兜底可解决。
     * @return 可用命令；全部失败返回 null，并把每个候选的失败原因写入错误日志。
     */
    private static String resolveNode() {
        List<String> diagnostics = new java.util.ArrayList<>();
        for (String candidate : candidateNodeCommands()) {
            Probe probe = probeNode(candidate);
            if (probe.ok()) {
                RailwayAddon.LOGGER.info("[railway-plus] 检测到 Node：{}（{}）", probe.command(), probe.detail());
                return probe.command();
            }
            diagnostics.add(candidate + " -> " + probe.detail());
        }
        for (String d : diagnostics) {
            RailwayAddon.LOGGER.error("[railway-plus] Node 候选探测失败：{}", d);
        }
        return null;
    }

    /** 收集待探测的 Node 命令：配置命令优先，其次常见安装目录与 nvm 版本目录。 */
    private static List<String> candidateNodeCommands() {
        List<String> commands = new java.util.ArrayList<>();
        commands.add(RailwayConfig.nodeCommand());
        if (System.getProperty("os.name", "").toLowerCase().startsWith("windows")) {
            String[] envVars = {"ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"};
            for (String env : envVars) {
                String base = System.getenv(env);
                if (base == null || base.isBlank()) continue;
                Path exe = Path.of(base, "nodejs", "node.exe");
                if (Files.isRegularFile(exe)) commands.add(exe.toString());
            }
            String appData = System.getenv("APPDATA");
            if (appData != null) {
                Path nvmRoot = Path.of(appData, "nvm");
                if (Files.isDirectory(nvmRoot)) {
                    try (var dirs = Files.newDirectoryStream(nvmRoot)) {
                        for (Path dir : dirs) {
                            Path exe = dir.resolve("node.exe");
                            if (Files.isRegularFile(exe)) commands.add(exe.toString());
                        }
                    } catch (IOException ignored) {
                        // 忽略遍历异常，继续其他候选。
                    }
                }
            }
        }
        return commands.stream().distinct().toList();
    }

    /** 执行 `<command> --version`，2 秒内退出码 0 且输出版本号即视为可用。 */
    private static Probe probeNode(String command) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command, "--version");
            pb.redirectErrorStream(true);
            p = pb.start();
            boolean finished = p.waitFor(2, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return new Probe(false, command, "超时（2 秒未退出）");
            }
            byte[] out = p.getInputStream().readAllBytes();
            String version = new String(out, StandardCharsets.UTF_8).trim();
            int code = p.exitValue();
            if (code == 0 && version.matches(".*v?\\d+\\.\\d+.*")) {
                return new Probe(true, command, version);
            }
            return new Probe(false, command, "退出码 " + code + "，输出：" + version);
        } catch (Throwable t) {
            return new Probe(false, command, String.valueOf(t.getMessage()));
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
        resolvedNode = null;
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

    private static Map<String, String> environment(Path root, int ticketPort, int adminPort, int dispatchPort) {
        Map<String, String> env = new HashMap<>();
        env.put("QJ_ROOT_DIR", root.resolve("embedded").toAbsolutePath().toString());
        env.put("QJ_CONFIG_DIR", root.resolve("embedded").toAbsolutePath().toString());
        env.put("QJ_DATA_DIR", root.resolve("data").toAbsolutePath().toString());
        env.put("PORT", String.valueOf(ticketPort));
        env.put("ADMIN_PORT", String.valueOf(adminPort));
        env.put("TICKET_PORT", String.valueOf(ticketPort));
        env.put("DISPATCH_PORT", String.valueOf(dispatchPort));
        env.put("NODE_PATH", root.resolve("embedded").resolve("ticket").resolve("node_modules").toAbsolutePath().toString());
        return env;
    }

    private static Process launch(Path embedded, Path script, Map<String, String> env) throws IOException {
        Path scriptPath = embedded.resolve(script);
        if (!Files.isRegularFile(scriptPath)) throw new IOException("内嵌脚本不存在：" + script);

        String nodeCmd = resolvedNode != null ? resolvedNode : RailwayConfig.nodeCommand();
        ProcessBuilder builder = new ProcessBuilder(nodeCmd, scriptPath.toAbsolutePath().toString());
        builder.directory(embedded.toFile());
        builder.inheritIO();
        builder.environment().putAll(env);
        applyNodePath(builder.environment());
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
        applyNodePath(builder.environment());
        Process process = builder.start();
        int exitCode = process.waitFor();
        if (exitCode != 0) throw new IOException("npm 命令失败，退出码 " + exitCode + "：" + String.join(" ", args));
    }

    private static String npmCommand() {
        boolean windows = System.getProperty("os.name", "").toLowerCase().startsWith("windows");
        String npm = windows ? "npm.cmd" : "npm";
        String nodeCommand = resolvedNode != null ? resolvedNode : RailwayConfig.nodeCommand();
        Path nodePath = Path.of(nodeCommand);
        if (nodePath.isAbsolute() || (!nodeCommand.equals("node") && !nodeCommand.equals("node.exe"))) {
            Path sibling = nodePath.resolveSibling(windows ? "npm.cmd" : "npm");
            if (Files.exists(sibling)) npm = sibling.toString();
        }
        return npm;
    }

    /** 把 Node 所在目录补到子进程 PATH 前，避免父进程 PATH 未刷新导致 npm/node 互相找不到。 */
    private static void applyNodePath(Map<String, String> env) {
        if (resolvedNode == null) return;
        Path nodeExe = Path.of(resolvedNode);
        if (!Files.isRegularFile(nodeExe)) return;
        Path parent = nodeExe.getParent();
        if (parent == null) return;
        String dir = parent.toAbsolutePath().toString();
        boolean windows = System.getProperty("os.name", "").toLowerCase().startsWith("windows");
        String key = windows ? "Path" : "PATH";
        String sep = windows ? ";" : ":";
        String old = env.get(key);
        env.put(key, old == null || old.isBlank() ? dir : dir + sep + old);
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
