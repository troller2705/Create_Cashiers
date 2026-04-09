package com.troller2705.create_cashiers.block;

import com.troller2705.create_cashiers.Create_cashiers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

public class CashRegisterBlock extends Block implements EntityBlock {

    public CashRegisterBlock(Properties properties) {
        super(properties);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        // We will link this to our BlockEntity registry object shortly
        return Create_cashiers.CASH_REGISTER_BE.get().create(pos, state);
    }
}