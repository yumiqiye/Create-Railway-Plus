package qingjiang.railway;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 世界保护 / 权限模组兼容桥（需求 #147）。
 *
 * <p>编译期不硬依赖 ArcadiaGuard / LuckPerms：二者缺席、版本差异或反射失败时一律降级为放行，
 * 不安装任何保护/权限模组也能正常使用购票机、闸机等设备。
 *
 * <p>判定顺序：
 * <ol>
 *   <li>管理员（OP 等级 ≥2）直接放行；</li>
 *   <li>ArcadiaGuard：按区域 {@code BLOCK_INTERACT} 交互 flag 判定，被区域规则拦截则拒绝；</li>
 *   <li>LuckPerms：按配置节点（默认 {@code railway.use}）判定，显式拒绝(FALSE)拦截；
 *       白名单模式下未设置(UNDEFINED)也拦截；</li>
 *   <li>其余情况放行。</li>
 * </ol>
 */
public final class RailwayGuardCompat {
    private RailwayGuardCompat() {}

    private static boolean probed;
    private static boolean agAvailable;
    private static boolean lpAvailable;

    // ArcadiaGuard 反射缓存
    private static Method agGet;
    private static Method agCheckFlag;
    private static Object agInteractFlag;

    // LuckPerms 反射缓存
    private static Method lpGet;
    private static Method lpUserManager;
    private static Method lpGetUser;
    private static Method lpCachedData;
    private static Method lpPermissionData;
    private static Method lpCheckPermission;
    private static Method lpPlayerAdapter;
    private static Method lpAdapterPermissionData;

    private static final Set<String> WARNED = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private static void probe() {
        if (probed) return;
        probed = true;

        // ---- ArcadiaGuard ----
        try {
            Class<?> api = Class.forName("com.arcadia.arcadiaguard.api.ArcadiaGuardAPI");
            Class<?> flag = Class.forName("com.arcadia.arcadiaguard.api.flag.Flag");
            Class<?> builtin = Class.forName("com.arcadia.arcadiaguard.flag.BuiltinFlags");
            agGet = api.getMethod("get");
            agCheckFlag = api.getMethod("checkFlag", ServerPlayer.class, BlockPos.class, flag);
            agInteractFlag = builtin.getField("BLOCK_INTERACT").get(null);
            agAvailable = agGet != null && agCheckFlag != null && agInteractFlag != null;
        } catch (Throwable t) {
            agAvailable = false;
        }

        // ---- LuckPerms ----
        try {
            Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider");
            Class<?> lp = Class.forName("net.luckperms.api.LuckPerms");
            Class<?> userMgr = Class.forName("net.luckperms.api.model.user.UserManager");
            Class<?> holder = Class.forName("net.luckperms.api.model.PermissionHolder");
            Class<?> cdm = Class.forName("net.luckperms.api.cacheddata.CachedDataManager");
            Class<?> cpd = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData");
            Class<?> adapter = Class.forName("net.luckperms.api.platform.PlayerAdapter");

            lpGet = provider.getMethod("get");
            lpUserManager = lp.getMethod("getUserManager");
            lpGetUser = userMgr.getMethod("getUser", UUID.class);
            lpCachedData = holder.getMethod("getCachedData");
            lpPermissionData = cdm.getMethod("getPermissionData");
            lpCheckPermission = cpd.getMethod("checkPermission", String.class);
            lpPlayerAdapter = lp.getMethod("getPlayerAdapter", Class.class);
            lpAdapterPermissionData = adapter.getMethod("getPermissionData", Player.class);
            lpAvailable = lpGet != null;
        } catch (Throwable t) {
            lpAvailable = false;
        }
    }

    /**
     * 判断玩家能否在指定位置使用本模组设备（购票机 / 闸机 / 终端等）。
     * @return true 允许使用；false 被保护区域规则或权限节点拒绝。
     */
    public static boolean canInteract(ServerPlayer player, BlockPos pos) {
        if (player == null) return true;
        if (!RailwayConfig.guardCompatEnabled()) return true;
        if (player.hasPermissions(2)) return true;
        probe();

        if (agAvailable && !allowByArcadia(player, pos)) return false;
        if (lpAvailable && !allowByLuckPerms(player)) return false;
        return true;
    }

    /** ArcadiaGuard：被区域交互规则拦截时拒绝；未落入任何区域或反射异常时放行。 */
    private static boolean allowByArcadia(ServerPlayer player, BlockPos pos) {
        try {
            Object api = agGet.invoke(null);
            if (api == null) return true;
            Object result = agCheckFlag.invoke(api, player, pos, agInteractFlag);
            if (result == null) return true;
            Method blocked = result.getClass().getMethod("blocked");
            Object value = blocked.invoke(result);
            return !(value instanceof Boolean && (Boolean) value);
        } catch (Throwable t) {
            warn("arcadia", t);
            return true;
        }
    }

    /** LuckPerms：FALSE 拒绝；TRUE 放行；UNDEFINED 按白名单配置决定。 */
    private static boolean allowByLuckPerms(ServerPlayer player) {
        Object data = null;
        try {
            Object lp = lpGet.invoke(null);
            if (lp == null) return true;

            Object manager = lpUserManager.invoke(lp);
            Object user = manager == null ? null : lpGetUser.invoke(manager, player.getUUID());
            if (user != null) {
                Object cached = lpCachedData.invoke(user);
                if (cached != null) data = lpPermissionData.invoke(cached);
            }
            // 在线用户尚未加载缓存时，回退到 PlayerAdapter 直接按在线上下文计算
            if (data == null) {
                Object adapter = lpPlayerAdapter.invoke(lp, Player.class);
                if (adapter != null) data = lpAdapterPermissionData.invoke(adapter, player);
            }
            if (data == null) return true;

            Object tri = lpCheckPermission.invoke(data, RailwayConfig.permissionNode());
            if (tri instanceof Enum<?> state) {
                return switch (state.name()) {
                    case "TRUE" -> true;
                    case "FALSE" -> false;
                    default -> !RailwayConfig.permissionWhitelist();
                };
            }
            return true;
        } catch (Throwable t) {
            warn("luckperms", t);
            return true;
        }
    }

    private static void warn(String where, Throwable t) {
        if (!WARNED.add(where)) return;
        RailwayAddon.LOGGER.warn("[guard] {} 兼容桥异常（已降级放行）: {}", where, t.toString());
    }
}
