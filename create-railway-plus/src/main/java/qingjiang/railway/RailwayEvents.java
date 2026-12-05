package qingjiang.railway;

import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import qingjiang.railway.ModItems;
import qingjiang.railway.block.VehicleDisplayUpdater;
import qingjiang.railway.dispatch.DispatchConfig;
import qingjiang.railway.dispatch.DispatchService;
import qingjiang.railway.dispatch.DispatchSyncNet;
import qingjiang.railway.menu.RailwayVendorMenu;

import java.nio.file.Path;

/** 方块交互、闸机刷卡、设置同步全部通过 NeoForge 事件完成。 */
public final class RailwayEvents {
    private static int tickCounter = 0;

    private RailwayEvents() {}

    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent event) {
        Path dispatchDir = FMLPaths.CONFIGDIR.get().resolve("railway_plus");
        RailwayDispatch.init(dispatchDir);
        DispatchService.CONFIG = DispatchConfig.load(dispatchDir.resolve("dispatch.json"));
        DispatchService.SERVICE = new DispatchService(DispatchService.CONFIG);
        DispatchService.SERVICE.startWeb();
        int dispatchPort = DispatchService.SERVICE != null ? DispatchService.SERVICE.port() : 2217;

        EmbeddedWebService.startIfEnabled(dispatchPort);
        RailwayStore.load(event.getServer());
        RailwaySettings.refreshAsync();
        RailwayStore.refreshRemoteAsync();
        RailwayStore.refreshDeviceConfigAsync();
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        RailwayStore.save(event.getServer());
        RailwayStore.unload();
        EmbeddedWebService.stop();
        if (DispatchService.SERVICE != null) {
            DispatchService.SERVICE.stop();
            DispatchService.CONFIG.save();
            DispatchService.SERVICE = null;
            DispatchService.CONFIG = null;
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        DispatchSyncNet.onPlayerLeave(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onClientLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        DispatchSyncNet.sendSubscribe();
    }

    @SubscribeEvent
    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (DispatchService.SERVICE != null) DispatchService.SERVICE.clearRemote();
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (++tickCounter % 1200 == 0) {
            RailwaySettings.refreshAsync();
            RailwayStore.refreshRemoteAsync();
            RailwayStore.refreshDeviceConfigAsync();
        }
        var server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (tickCounter % 1200 == 600) {
                    OrderNotifier.refresh(player);
                }
            }
            if (DispatchService.SERVICE != null) DispatchService.SERVICE.onEndTick(server);
            EmbeddedWebService.notifyPlayers(server);
            RailwayStationParticles.tick(server);
            if (tickCounter % 20 == 0) {
                VehicleDisplayUpdater.tick(server);
            }
        }
    }

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        BlockPos pos = event.getPos();
        BlockState state = event.getLevel().getBlockState(pos);
        boolean client = event.getLevel().isClientSide();

        if (CrhCompat.isTicketVendor(state)) {
            if (client) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
                return;
            }
            if (!(event.getEntity() instanceof ServerPlayer player)) return;
            boolean handled = handleVendor(player, event.getItemStack(), pos, state);
            if (handled) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
            }
            return;
        }

        if (CrhCompat.isGate(state)) {
            ItemStack stack = event.getItemStack();
            if (stack.is(ModItems.ADMIN_CARD.get())) {
                if (client) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.SUCCESS);
                    return;
                }
                if (!(event.getEntity() instanceof ServerPlayer player)) return;
                if (!isAdmin(player)) {
                    player.displayClientMessage(Component.literal("管理员闸机卡仅限工作人员使用")
                            .withStyle(ChatFormatting.RED), true);
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                    return;
                }
                RailwayStore.GateSetting setting = RailwayStore.gate(player.level(), pos, state);
                CrhCompat.openGate(player.level(), pos);
                String message = "管理员卡放行";
                RailwayStore.setGateMessage(player.level(), pos, setting, message, 6000L);
                player.displayClientMessage(Component.literal(message).withStyle(ChatFormatting.GREEN), true);
                broadcast(player, pos, setting, message);
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
                return;
            }
            boolean ticketLike = stack.isEmpty() || TicketNbt.isIdCard(stack) || TicketNbt.hasTicket(stack)
                    || CrhCompat.isVoucher(stack) || CrhCompat.isWrench(stack);
            if (!ticketLike && !isAdmin(event.getEntity())) return;
            if (client) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
                return;
            }
            if (!(event.getEntity() instanceof ServerPlayer player)) return;
            boolean handled = handleGate(player, stack, pos, state);
            if (handled) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
            }
        }
    }

    private static boolean handleVendor(ServerPlayer player, ItemStack stack, BlockPos pos, BlockState state) {
        if (!RailwayGuardCompat.canInteract(player, pos)) {
            player.displayClientMessage(Component.literal("你没有在此区域使用购票机的权限，请联系工作人员")
                    .withStyle(ChatFormatting.RED), true);
            return true;
        }
        RailwayStore.VendorSetting vendor = RailwayStore.vendor(player.level(), pos);
        if ("disabled".equals(vendor.status)) {
            player.displayClientMessage(Component.literal("该购票机已停用，请联系工作人员")
                    .withStyle(ChatFormatting.RED), true);
            return true;
        }
        if ("maintenance".equals(vendor.status)) {
            player.displayClientMessage(Component.literal("该购票机正在维护，暂不可用")
                    .withStyle(ChatFormatting.YELLOW), true);
            return true;
        }
        RailwayStore.CardData stored = RailwayStore.cardAt(player.level(), pos);
        if (MetroNbt.isMetroCard(stack)) {
            if (stored != null && !stored.metroCardSnbt.isBlank()) {
                player.displayClientMessage(Component.literal("售票机内已有地铁卡，请先 Shift+右键取出")
                        .withStyle(ChatFormatting.YELLOW), true);
                return true;
            }
            RailwayStore.CardData data = stored == null ? new RailwayStore.CardData() : stored;
            data.updateMetroCardFrom(stack);
            RailwayStore.putCard(player.level(), pos, data);
            stack.shrink(1);
            RailwayStore.save(player.getServer());
            player.displayClientMessage(Component.literal("地铁卡已识别，再次右键售票机即可打开窗口")
                    .withStyle(ChatFormatting.AQUA), true);
            return true;
        }
        if (TicketNbt.isIdCard(stack)) {
            String idNo = TicketNbt.idCardNumber(stack);
            if (idNo.isBlank()) {
                TicketNbt.writeIdentity(stack, player.getGameProfile().getName(),
                        qingjiang.railway.item.IdCardItem.generateId(player.getUUID()));
                idNo = TicketNbt.idCardNumber(stack);
            }
            RailwayStore.CardData data = stored == null ? new RailwayStore.CardData() : stored;
            RailwayStore.CardData identity = RailwayStore.CardData.fromStack(stack);
            data.name = identity.name;
            data.idNo = identity.idNo;
            data.ticketSnbt = identity.ticketSnbt;
            RailwayStore.putCard(player.level(), pos, data);
            stack.shrink(1);
            RailwayStore.save(player.getServer());
            player.displayClientMessage(Component.literal("身份证已识别，再次右键售票机即可打开窗口")
                    .withStyle(ChatFormatting.AQUA), true);
            return true;
        }
        if (stack.isEmpty()) {
            if (stored != null && player.isShiftKeyDown()) {
                if (!stored.metroCardSnbt.isBlank()) {
                    ItemStack metro = stored.toMetroStack();
                    stored.metroCardSnbt = "";
                    if (stored.name.isBlank() && stored.idNo.isBlank() && stored.ticketSnbt.isBlank()) {
                        RailwayStore.removeCard(player.level(), pos);
                    } else {
                        RailwayStore.putCard(player.level(), pos, stored);
                    }
                    if (!player.getInventory().add(metro)) player.drop(metro, false);
                    RailwayStore.save(player.getServer());
                    player.displayClientMessage(Component.literal("已取回地铁卡").withStyle(ChatFormatting.GREEN), true);
                    return true;
                }
                ItemStack card = stored.toStack();
                if (!player.getInventory().add(card)) player.drop(card, false);
                RailwayStore.removeCard(player.level(), pos);
                RailwayStore.save(player.getServer());
                player.displayClientMessage(Component.literal("已取回身份证").withStyle(ChatFormatting.GREEN), true);
                return true;
            }
            if (stored != null) {
                openVendor(player, pos, state);
                return true;
            }
            player.displayClientMessage(Component.literal("请先用身份证或地铁卡右键售票机").withStyle(ChatFormatting.RED), true);
            return true;
        }
        player.displayClientMessage(Component.literal("请先用身份证右键售票机").withStyle(ChatFormatting.YELLOW), true);
        return false;
    }

    private static void openVendor(ServerPlayer player, BlockPos pos, BlockState state) {
        String station = CrhCompat.stationNameAt(player.level(), pos);
        RailwayStore.CardData card = RailwayStore.cardAt(player.level(), pos);
        String name = card == null ? "" : card.name;
        String idNo = card == null ? "" : card.idNo;
        String metroCardNo = "";
        String metroBalance = "";
        if (card != null && !card.metroCardSnbt.isBlank()) {
            ItemStack metro = card.toMetroStack();
            if (MetroNbt.isMetroCard(metro)) {
                metroCardNo = MetroNbt.cardNo(metro);
                metroBalance = String.valueOf(MetroNbt.balance(metro));
            }
        }
        Component title = Component.literal("TVM\u0001" + station + "\u0001" + name + "\u0001" + idNo
                + "\u0001" + metroCardNo + "\u0001" + metroBalance);
        player.openMenu(new SimpleMenuProvider(
                (id, inventory, p) -> new RailwayVendorMenu(id, inventory), title));
    }

    private static boolean handleGate(ServerPlayer player, ItemStack stack, BlockPos pos, BlockState state) {
        boolean gateTool = stack.is(ModItems.GATE_TOOL.get()) || CrhCompat.isWrench(stack);
        if (isAdmin(player) && gateTool) {
            RailwayStore.GateSetting setting = RailwayStore.gate(player.level(), pos, state);
            String message;
            if (player.isShiftKeyDown()) {
                message = cycleGateAccess(setting);
            } else {
                setting.type = (setting.type + 1) % 3;
                message = "闸机类型：" + GateLogic.typeName(setting.type) + "　" + describeGateAccess(setting);
            }
            RailwayStore.save(player.getServer());
            player.displayClientMessage(Component.literal(message).withStyle(ChatFormatting.AQUA), true);
            broadcast(player, pos, setting, message);
            return true;
        }
        boolean metroTicket = MetroNbt.isMetroTicket(stack);
        boolean metroCard = MetroNbt.isMetroCard(stack);
        boolean ticketLike = stack.isEmpty() || TicketNbt.isIdCard(stack) || TicketNbt.hasTicket(stack)
                || CrhCompat.isVoucher(stack) || metroTicket || metroCard;
        if (!ticketLike || CrhCompat.isWrench(stack)) return false;

        if (!RailwayGuardCompat.canInteract(player, pos)) {
            String denied = "你没有在此区域通行或检票的权限，请联系工作人员";
            GateLogic.notifyPlayer(player, denied, false);
            RailwayStore.GateSetting deniedSetting = RailwayStore.gate(player.level(), pos, state);
            RailwayStore.setGateMessage(player.level(), pos, deniedSetting, denied, 6000L);
            playGateSound(player, false);
            return true;
        }

        RailwayStore.GateSetting setting = RailwayStore.gate(player.level(), pos, state);
        String station = CrhCompat.stationNameAt(player.level(), pos);

        // #143 单向闸机：不检票，仅允许沿闸机朝向(FACING)方向通过，从反向靠近则拦截。
        if (setting.oneWay) {
            Direction facing = state.getValue(qingjiang.railway.block.RailwayGateBlock.FACING);
            double along = (player.getX() - (pos.getX() + 0.5)) * facing.getStepX()
                    + (player.getZ() - (pos.getZ() + 0.5)) * facing.getStepZ();
            if (along > 0) {
                String denied = "此闸机为单向通道，请从另一侧通行";
                GateLogic.notifyPlayer(player, denied, false);
                RailwayStore.setGateMessage(player.level(), pos, setting, denied, 6000L);
                broadcast(player, pos, setting, denied);
                playGateSound(player, false);
                return true;
            }
            String passMsg = "单向通行";
            CrhCompat.openGate(player.level(), pos);
            GateLogic.notifyPlayer(player, passMsg, true);
            RailwayStore.setGateMessage(player.level(), pos, setting, passMsg, 6000L);
            broadcast(player, pos, setting, passMsg);
            playGateSound(player, true);
            return true;
        }

        if (metroTicket || metroCard) {
            String mName = metroTicket ? MetroNbt.ticketPlayerName(stack) : MetroNbt.cardPlayerName(stack);
            if (BlacklistSync.isBlocked("metro", mName, "")) {
                String blocked = "该乘客已被列入地铁黑名单，禁止通行";
                GateLogic.notifyPlayer(player, blocked, false);
                RailwayStore.setGateMessage(player.level(), pos, setting, blocked, 6000L);
                broadcast(player, pos, setting, blocked);
                playGateSound(player, false);
                return true;
            }
            String message;
            boolean ok;
            if (metroTicket) {
                if (MetroNbt.ticketUsed(stack)) {
                    message = "地铁票已使用或已失效，请联系工作人员";
                    ok = false;
                } else {
                    MetroNbt.markTicketUsed(stack);
                    message = "地铁检票成功 · " + mName;
                    ok = true;
                }
            } else {
                if (setting.type == RailwayStore.GATE_EXIT) {
                    String entry = MetroNbt.entryStation(stack);
                    if (entry.isBlank()) {
                        message = "储值卡无进站记录，请联系工作人员";
                        ok = false;
                    } else {
                        try {
                            JsonObject body = new JsonObject();
                            body.addProperty("cardNo", MetroNbt.cardNo(stack));
                            body.addProperty("from", entry);
                            body.addProperty("to", station == null ? "" : station);
                            JsonObject envelope = RailwayWeb.blockingPost("/railway/metro/cards", body, 4000);
                            JsonObject card = RailwayWeb.data(envelope);
                            MetroNbt.writeCard(stack, card);
                            MetroNbt.setEntryStation(stack, "");
                            message = "出站扣费成功 · 余额 " + MetroNbt.balance(stack) + " 元（" + entry + " → " + station + "）";
                            ok = true;
                        } catch (Exception e) {
                            message = "出站扣费失败：" + e.getMessage();
                            ok = false;
                        }
                    }
                } else {
                    if (MetroNbt.balance(stack) <= 0) {
                        message = "储值卡余额不足，请先充值";
                        ok = false;
                    } else {
                        MetroNbt.setEntryStation(stack, station == null ? "" : station);
                        message = "进站刷卡成功 · 余额 " + MetroNbt.balance(stack) + " 元";
                        ok = true;
                    }
                }
            }
            GateLogic.notifyPlayer(player, message, ok);
            RailwayStore.setGateMessage(player.level(), pos, setting, message, 6000L);
            broadcast(player, pos, setting, message);
            if (ok) CrhCompat.openGate(player.level(), pos);
            playGateSound(player, ok);
            return true;
        }

        if (TicketNbt.isIdCard(stack) && !TicketNbt.hasTicket(stack)) {
            OrderGateSync.tryMirrorFromBackend(player, stack);
        }
        GateLogic.Result result = GateLogic.validate(stack, setting.type, setting.disabled, station);
        if (result.allowed()) {
            // #142 席别限定闸机：仅放行指定席别（如商务座）。
            if (!setting.requiredSeat.isBlank()) {
                String seat = TicketNbt.seatType(stack);
                if (!setting.requiredSeat.trim().equalsIgnoreCase(seat.trim())) {
                    String msg = "本闸机仅限" + setting.requiredSeat + "乘客通行"
                            + (seat.isBlank() ? "" : "，您的席别为 " + seat);
                    GateLogic.notifyPlayer(player, msg, false);
                    RailwayStore.setGateMessage(player.level(), pos, setting, msg, 6000L);
                    broadcast(player, pos, setting, msg);
                    playGateSound(player, false);
                    return true;
                }
            }
            String pName = OrderGateSync.passengerName(stack);
            String pIdNo = OrderGateSync.passengerIdNo(stack);
            if (BlacklistSync.isBlocked("highspeed", pName, pIdNo)) {
                String blocked = "该乘客已被列入高铁黑名单，禁止通行";
                GateLogic.notifyPlayer(player, blocked, false);
                RailwayStore.setGateMessage(player.level(), pos, setting, blocked, 6000L);
                broadcast(player, pos, setting, blocked);
                playGateSound(player, false);
                return true;
            }
            String message = GateLogic.pass(stack, setting.type, station);
            GateLogic.notifyPlayer(player, message, true);
            if (setting.type == RailwayStore.GATE_ENTRY || setting.type == RailwayStore.GATE_CHECK) {
                OrderGateSync.markEntered(stack, OrderGateSync.passengerName(stack),
                        setting.type == RailwayStore.GATE_ENTRY ? "entry-gate" : "checkin-gate");
            }
            CrhCompat.openGate(player.level(), pos);
            RailwayStore.setGateMessage(player.level(), pos, setting, message, 6000L);
            broadcast(player, pos, setting, message);
            playGateSound(player, true);
        } else {
            GateLogic.notifyPlayer(player, result.message(), false);
            RailwayStore.setGateMessage(player.level(), pos, setting, result.message(), 6000L);
            broadcast(player, pos, setting, result.message());
            playGateSound(player, false);
        }
        return true;
    }

    /** #145/#143/#142：Shift+闸机工具循环 常规检票 → 单向通行 → 商务座 → 一等座 → 二等座 → 常规。 */
    private static String cycleGateAccess(RailwayStore.GateSetting setting) {
        String[] seats = {"商务座", "一等座", "二等座"};
        int idx;
        if (setting.oneWay) {
            idx = 1;
        } else if (setting.requiredSeat.isBlank()) {
            idx = 0;
        } else {
            idx = 2;
            for (int i = 0; i < seats.length; i++) {
                if (seats[i].equals(setting.requiredSeat)) {
                    idx = 2 + i;
                    break;
                }
            }
        }
        int next = (idx + 1) % (seats.length + 2);
        setting.oneWay = false;
        setting.requiredSeat = "";
        if (next == 1) {
            setting.oneWay = true;
        } else if (next >= 2) {
            setting.requiredSeat = seats[next - 2];
        }
        return describeGateAccess(setting);
    }

    private static String describeGateAccess(RailwayStore.GateSetting setting) {
        if (setting.oneWay) return "通行模式：单向通行（不检票）";
        if (!setting.requiredSeat.isBlank()) return "通行模式：仅限" + setting.requiredSeat;
        return "通行模式：常规检票";
    }

    private static void playGateSound(ServerPlayer player, boolean success) {
        SoundEvent event = (success ? SoundEvents.NOTE_BLOCK_BELL : SoundEvents.NOTE_BLOCK_BASS).value();
        player.level().playSound(null, player.blockPosition(), event, SoundSource.PLAYERS, 0.8f, success ? 1.0f : 0.7f);
    }

    private static boolean isAdmin(Player player) {
        return player instanceof ServerPlayer serverPlayer && serverPlayer.hasPermissions(2);
    }

    private static void broadcast(ServerPlayer player, BlockPos pos, RailwayStore.GateSetting setting, String message) {
        // 用户要求取消闸机上方悬浮字，提示只走动作栏/聊天栏；这里保留空方法以兼容旧调用点。
    }
}
