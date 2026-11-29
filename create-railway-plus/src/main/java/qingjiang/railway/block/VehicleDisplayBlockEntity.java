package qingjiang.railway.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import qingjiang.railway.ModBlockEntities;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 车辆走字屏持久化文本：线路、终到站、下一站与预计到达时刻。 */
public class VehicleDisplayBlockEntity extends BlockEntity {
    private String line = "";
    private String destination = "";
    private String nextStation = "";
    private String etaClock = "";

    /** 已加载的车载屏实体，供服务端调度绑定定时刷新。 */
    private static final Set<VehicleDisplayBlockEntity> ACTIVE = ConcurrentHashMap.newKeySet();

    public VehicleDisplayBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.VEHICLE_DISPLAY.get(), pos, state);
    }

    public String line() {
        return line;
    }

    public String destination() {
        return destination;
    }

    public String nextStation() {
        return nextStation;
    }

    public String etaClock() {
        return etaClock;
    }

    /** 命令手动设置文本（保留原有入口）。 */
    public void setText(String line, String destination, String nextStation) {
        update(line, destination, nextStation, this.etaClock);
    }

    /** 调度自动绑定后刷新文本与 ETA；无变化时不重复下发。 */
    public void setAuto(String line, String destination, String nextStation, String etaClock) {
        update(line, destination, nextStation, etaClock);
    }

    private void update(String line, String destination, String nextStation, String etaClock) {
        String newLine = line == null ? "" : line;
        String newDest = destination == null ? "" : destination;
        String newNext = nextStation == null ? "" : nextStation;
        String newEta = etaClock == null ? "" : etaClock;
        if (newLine.equals(this.line) && newDest.equals(this.destination)
                && newNext.equals(this.nextStation) && newEta.equals(this.etaClock)) {
            return;
        }
        this.line = newLine;
        this.destination = newDest;
        this.nextStation = newNext;
        this.etaClock = newEta;
        setChanged();
        if (level != null) level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
    }

    @Override
    public void onLoad() {
        super.onLoad();
        ACTIVE.add(this);
    }

    @Override
    public void setRemoved() {
        ACTIVE.remove(this);
        super.setRemoved();
    }

    public static Set<VehicleDisplayBlockEntity> active() {
        return ACTIVE;
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("line", line);
        tag.putString("destination", destination);
        tag.putString("nextStation", nextStation);
        tag.putString("etaClock", etaClock);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        line = tag.getString("line");
        destination = tag.getString("destination");
        nextStation = tag.getString("nextStation");
        etaClock = tag.getString("etaClock");
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
