package qingjiang.railway.block;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import qingjiang.railway.RailwayConfig;

/**
 * 模组自带闸机方块。碰撞箱坐标照搬原 Hexie 模组：
 * 普通闸机（gate_a，TurnstileBlock）与 CR 闸机（gate_b，TurnstileCRBlock）各用一套朝向 × 开/关 形状表。
 * 注意 {@link Block#box} 接收的是像素坐标（0~16，内部自动除以 16），不要与 Shapes.box 的方块坐标混用。
 */
public class RailwayGateBlock extends Block {
    public static final BooleanProperty OPEN = BlockStateProperties.OPEN;
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;

    /** true = CR 闸机（gate_b），false = 普通闸机（gate_a）。 */
    private final boolean cr;

    public RailwayGateBlock(Properties properties) {
        this(properties, false);
    }

    public RailwayGateBlock(Properties properties, boolean cr) {
        super(properties);
        this.cr = cr;
        registerDefaultState(stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(OPEN, false));
    }

    // ------------------------------------------------------------------
    // 普通闸机（TurnstileBlock）形状表，像素坐标
    // ------------------------------------------------------------------

    private static VoxelShape aOpen(Direction f) {
        return switch (f) {
            case NORTH -> Shapes.or(
                    Block.box(0, 0, 0, 3.5, 14, 16),
                    Block.box(15.0, 0, 0, 16, 14, 16));
            case SOUTH -> Shapes.or(
                    Block.box(12.5, 0, 0, 16, 14, 16),
                    Block.box(0, 0, 0, 1.0, 14, 16));
            case EAST -> Shapes.or(
                    Block.box(0, 0, 0, 16, 14, 3.5),
                    Block.box(0, 0, 15.0, 16, 14, 16));
            default -> Shapes.or( // WEST
                    Block.box(0, 0, 12.5, 16, 14, 16),
                    Block.box(0, 0, 0, 16, 14, 1.0));
        };
    }

    private static VoxelShape aClosed(Direction f) {
        return switch (f) {
            case NORTH -> Shapes.or(
                    Block.box(0, 0, 0, 3.5, 24, 16),
                    Block.box(15.0, 0, 0, 16, 24, 16),
                    Block.box(0, 0, 6.0, 16, 24, 10.0));
            case SOUTH -> Shapes.or(
                    Block.box(12.5, 0, 0, 16, 24, 16),
                    Block.box(0, 0, 0, 1.0, 24, 16),
                    Block.box(0, 0, 6.0, 16, 24, 10.0));
            case EAST -> Shapes.or(
                    Block.box(0, 0, 0, 16, 24, 3.5),
                    Block.box(0, 0, 15.0, 16, 24, 16),
                    Block.box(6.0, 0, 0, 10.0, 24, 16));
            default -> Shapes.or( // WEST
                    Block.box(0, 0, 12.5, 16, 24, 16),
                    Block.box(0, 0, 0, 16, 24, 1.0),
                    Block.box(6.0, 0, 0, 10.0, 24, 16));
        };
    }

    // ------------------------------------------------------------------
    // CR 闸机（TurnstileCRBlock）形状表，像素坐标；OPEN = 左右立柱，CLOSED 再加中间栏
    // ------------------------------------------------------------------

    private static VoxelShape bOpen(Direction f) {
        return switch (f) {
            case NORTH -> Shapes.or(
                    Block.box(0, 0, -5.0, 4.0, 18, 21.0),
                    Block.box(15.0, 0, -5.0, 16, 18, 21.0));
            case SOUTH -> Shapes.or(
                    Block.box(12.0, 0, -5.0, 16, 18, 21.0),
                    Block.box(0, 0, -5.0, 1.0, 18, 21.0));
            case EAST -> Shapes.or(
                    Block.box(-5.0, 0, 15.0, 21.0, 18, 16),
                    Block.box(-5.0, 0, 0, 21.0, 18, 4.0));
            default -> Shapes.or( // WEST
                    Block.box(-5.0, 0, 0, 21.0, 18, 1.0),
                    Block.box(-5.0, 0, 12.0, 21.0, 18, 16));
        };
    }

    private static VoxelShape bClosed(Direction f) {
        // #146：封闭状态整体加高到 1.5 米（24px），防止玩家跳过；开门状态仍用 bOpen 的矮立柱。
        VoxelShape pillars = switch (f) {
            case NORTH -> Shapes.or(
                    Block.box(0, 0, -5.0, 4.0, 24, 21.0),
                    Block.box(15.0, 0, -5.0, 16, 24, 21.0));
            case SOUTH -> Shapes.or(
                    Block.box(12.0, 0, -5.0, 16, 24, 21.0),
                    Block.box(0, 0, -5.0, 1.0, 24, 21.0));
            case EAST -> Shapes.or(
                    Block.box(-5.0, 0, 15.0, 21.0, 24, 16),
                    Block.box(-5.0, 0, 0, 21.0, 24, 4.0));
            default -> Shapes.or( // WEST
                    Block.box(-5.0, 0, 0, 21.0, 24, 1.0),
                    Block.box(-5.0, 0, 12.0, 21.0, 24, 16));
        };
        VoxelShape bar = switch (f) {
            case NORTH -> Block.box(4.0, 0, 9.0, 15.0, 24, 10.0);
            case SOUTH -> Block.box(1.0, 0, 6.0, 12.0, 24, 7.0);
            case EAST -> Block.box(6.0, 0, 4.0, 7.0, 24, 15.0);
            default -> Block.box(9.0, 0, 1.0, 10.0, 24, 12.0);
        };
        return Shapes.or(pillars, bar);
    }

    private VoxelShape shape(BlockState state) {
        Direction facing = state.getValue(FACING);
        boolean open = state.getValue(OPEN);
        if (cr) {
            return open ? bOpen(facing) : bClosed(facing);
        }
        return open ? aOpen(facing) : aClosed(facing);
    }

    @Override
    protected MapCodec<? extends Block> codec() {
        return simpleCodec(RailwayGateBlock::new);
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, OPEN);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    public static boolean openGate(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof RailwayGateBlock)) return false;
        if (!state.getValue(OPEN)) {
            level.setBlock(pos, state.setValue(OPEN, true), 3);
        }
        level.playSound(null, pos, SoundEvents.IRON_DOOR_OPEN, SoundSource.BLOCKS, 0.9F, 1.0F);
        level.scheduleTick(pos, state.getBlock(), RailwayConfig.gateOpenTicks());
        return true;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state);
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (state.getValue(OPEN)) {
            level.setBlock(pos, state.setValue(OPEN, false), 3);
        }
    }
}
