package com.tico.mineagent.scheduler;

import java.util.Iterator;
import java.util.NoSuchElementException;
import net.minecraft.core.BlockPos;

/** Lazy box traversal in the original Y/Z/X order, without a per-region position list. */
public final class BlockBoxCursor implements Iterator<BlockPos> {
    private final BlockPos min;
    private final BlockPos max;
    private int x, y, z;
    private boolean finished;

    public BlockBoxCursor(BlockPos min, BlockPos max) {
        this.min = min.immutable(); this.max = max.immutable();
        x = min.getX(); y = min.getY(); z = min.getZ();
        finished = x > max.getX() || y > max.getY() || z > max.getZ();
    }
    public boolean hasNext() { return !finished; }
    public BlockPos next() {
        if (finished) throw new NoSuchElementException();
        BlockPos result = new BlockPos(x, y, z);
        if (x != max.getX()) x++;
        else { x = min.getX(); if (z != max.getZ()) z++; else { z = min.getZ(); if (y != max.getY()) y++; else finished = true; } }
        return result;
    }
}
