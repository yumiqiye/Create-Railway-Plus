package qingjiang.railway.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import qingjiang.railway.ModBlocks;
import qingjiang.railway.block.VehicleDisplayBlock;
import qingjiang.railway.block.VehicleDisplayBlockEntity;

import java.util.List;

/**
 * 车载走字屏渲染：在方块朝向外表面绘制两行文字——
 * 上行 线路 → 终到站，下行 下一站 · 预计到达时刻。
 * 文本由服务端调度绑定后同步到方块实体，这里只做世界内字体绘制。
 */
public final class VehicleDisplayRenderer implements BlockEntityRenderer<VehicleDisplayBlockEntity> {

    public static final BlockEntityRendererProvider<VehicleDisplayBlockEntity> PROVIDER =
            context -> new VehicleDisplayRenderer();

    private VehicleDisplayRenderer() {}

    @Override
    public void render(VehicleDisplayBlockEntity display, float partialTick, PoseStack poseStack,
                       net.minecraft.client.renderer.MultiBufferSource buffers,
                       int packedLight, int packedOverlay) {
        Level level = display.getLevel();
        if (level == null) return;
        BlockState state = level.getBlockState(display.getBlockPos());
        if (!state.is(ModBlocks.VEHICLE_DISPLAY.get())) return;

        String line = display.line();
        String destination = display.destination();
        String next = display.nextStation();
        String eta = display.etaClock();
        if (line.isEmpty() && destination.isEmpty() && next.isEmpty()) return;

        String top = line.isEmpty() ? destination : line + " → " + destination;
        StringBuilder bottom = new StringBuilder();
        if (!next.isEmpty()) bottom.append(next);
        if (eta != null && !eta.isEmpty()) {
            if (bottom.length() > 0) bottom.append("  ");
            bottom.append("ETA ").append(eta);
        }
        if (top.isEmpty() && bottom.length() == 0) return;

        Direction facing = state.getValue(VehicleDisplayBlock.FACING);
        Font font = Minecraft.getInstance().font;

        poseStack.pushPose();
        poseStack.translate(0.5F, 0.5F, 0.5F);
        poseStack.mulPose(Axis.YP.rotationDegrees(yaw(facing)));
        poseStack.translate(0.0F, 0.0F, 0.502F);
        poseStack.scale(0.026F, 0.026F, 0.026F);

        Matrix4f matrix = poseStack.last().pose();
        if (!top.isEmpty()) {
            Component topComponent = Component.literal(top);
            int width = font.width(topComponent);
            font.drawInBatch(topComponent, -width / 2.0F, -12.0F,
                    0xFFFFFFFF, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, packedLight);
        }
        if (bottom.length() > 0) {
            Component bottomComponent = Component.literal(bottom.toString());
            int width = font.width(bottomComponent);
            font.drawInBatch(bottomComponent, -width / 2.0F, 0.0F,
                    0xFFFFE055, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, packedLight);
        }
        drawRoute(font, matrix, buffers, packedLight, display.stops(), display.nextIndex());
        poseStack.popPose();
    }

    /** 第三行：经停站序列（线路图），当前下一站黄色高亮，其余浅灰，站名超 4 字截断。 */
    private void drawRoute(Font font, Matrix4f matrix,
                           net.minecraft.client.renderer.MultiBufferSource buffers,
                           int packedLight, List<String> stops, int currentIndex) {
        if (stops == null || stops.isEmpty()) return;
        List<String> names = stops.stream().map(s -> s == null ? "" : (s.length() > 4 ? s.substring(0, 4) : s)).toList();
        Component sep = Component.literal("·");
        int sepWidth = font.width(sep);
        int total = 0;
        for (int i = 0; i < names.size(); i += 1) {
            if (i > 0) total += sepWidth;
            total += font.width(Component.literal(names.get(i)));
        }
        float x = -total / 2.0F;
        final float y = 10.0F;
        for (int i = 0; i < names.size(); i += 1) {
            if (i > 0) {
                font.drawInBatch(sep, x, y, 0xFF6B7785, false, matrix, buffers,
                        Font.DisplayMode.NORMAL, 0, packedLight);
                x += sepWidth;
            }
            Component c = Component.literal(names.get(i));
            int color = i == currentIndex ? 0xFFFFE055 : 0xFFB7C2CC;
            font.drawInBatch(c, x, y, color, false, matrix, buffers,
                    Font.DisplayMode.NORMAL, 0, packedLight);
            x += font.width(c);
        }
    }

    /** 把水平朝向换算成绕 Y 轴的偏航角，与方块模型朝向一致。 */
    private static float yaw(Direction facing) {
        return switch (facing) {
            case SOUTH -> 0.0F;
            case NORTH -> 180.0F;
            case EAST -> 90.0F;
            case WEST -> 270.0F;
            default -> 0.0F;
        };
    }
}
