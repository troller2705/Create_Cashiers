package com.troller2705.create_cashiers.block.entity;

import com.simibubi.create.AllDataComponents;
import com.simibubi.create.AllItems;
import com.simibubi.create.AllSoundEvents;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packagerLink.LogisticallyLinkedBehaviour.RequestType;
import com.simibubi.create.content.logistics.stockTicker.PackageOrder;
import com.simibubi.create.content.logistics.stockTicker.StockCheckingBlockEntity;
import com.simibubi.create.content.logistics.tableCloth.ShoppingListItem;
import com.troller2705.create_cashiers.Create_cashiers;
import dev.ithundxr.createnumismatics.content.backend.Coin;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.ItemStackHandler;

import javax.annotation.Nonnull;

public class CashRegisterBlockEntity extends StockCheckingBlockEntity {

    // Define our transaction phases
    public enum RegisterState {
        IDLE,             // Waiting for a receipt
        AWAITING_PAYMENT, // Receipt present, waiting for money
        PROCESSING,       // Doing the math and routing funds
        FULFILLMENT       // Asking the Create network for items
    }

    private RegisterState currentState = RegisterState.IDLE;
    private int currentTransactionCost = 0;

    // The internal inventory
    public final ItemStackHandler inventory = new ItemStackHandler(4) {
        @Override
        public boolean isItemValid(int slot, @Nonnull ItemStack stack) {
            switch (slot) {
                case 0:
                    // Owner Card validation
                    return true;
                case 1:
                    // Slot 1: Receipt Input. ONLY accept Create's Shopping List!
                    return stack.getItem() == AllItems.SHOPPING_LIST.get();
                case 2:
                    return currentState == RegisterState.AWAITING_PAYMENT;
                case 3:
                    return false;
                default:
                    return false;
            }
        }

        @Override
        protected void onContentsChanged(int slot) {
            super.onContentsChanged(slot);
            setChanged(); // Tells the game this block needs to be saved
        }
    };

    // Constructor fetches the registry type and passes it to StockCheckingBlockEntity
    public CashRegisterBlockEntity(BlockPos pos, BlockState state) {
        super(Create_cashiers.CASH_REGISTER_BE.get(), pos, state);
    }

    @Override
    public void tick() {
        super.tick();

        // Only run logic on the server side
        if (level == null || level.isClientSide) return;

        switch (currentState) {
            case IDLE:
                ItemStack listStack = inventory.getStackInSlot(1);

                if (!listStack.isEmpty() && listStack.getItem() == AllItems.SHOPPING_LIST.get()) {

                    ShoppingListItem.ShoppingList listData = listStack.get(AllDataComponents.SHOPPING_LIST);

                    if (listData != null) {
                        // Bake the entries exactly like the Stock Ticker!
                        InventorySummary paymentEntries = listData.bakeEntries(level, null).getSecond();

                        int totalRequiredSpurs = 0;
                        boolean invalidCurrencyDetected = false;

                        // Loop through the aggregated payment requirements
                        for (BigItemStack entry : paymentEntries.getStacksByCount()) {
                            ItemStack priceItem = entry.stack;

                            // getSpurValueOfItem() multiplies by the stack size, so we divide to get the single item value
                            int singleItemSpurValue = getSpurValueOfItem(priceItem) / Math.max(1, priceItem.getCount());

                            if (singleItemSpurValue > 0) {
                                // Multiply the single coin value by the total count the Shopping List is asking for
                                totalRequiredSpurs += (singleItemSpurValue * entry.count);
                            } else {
                                // The Table Cloth asked for a non-Numismatics item
                                invalidCurrencyDetected = true;
                                break;
                            }
                        }

                        // Only proceed if all required payments are valid coins
                        if (!invalidCurrencyDetected && totalRequiredSpurs > 0) {
                            this.currentTransactionCost = totalRequiredSpurs;
                            currentState = RegisterState.AWAITING_PAYMENT;
                        }
                    }
                }
                break;

            case AWAITING_PAYMENT:
                // If someone pulls the receipt out, cancel the transaction and go back to idle
                if (inventory.getStackInSlot(1).isEmpty()) {
                    currentState = RegisterState.IDLE;
                    break;
                }

                ItemStack paymentStack = inventory.getStackInSlot(2);
                int paymentSpurs = getSpurValueOfItem(paymentStack);

                if (paymentSpurs >= currentTransactionCost) {
                    ItemStack checkListStack = inventory.getStackInSlot(1);
                    ShoppingListItem.ShoppingList list = checkListStack.get(AllDataComponents.SHOPPING_LIST);

                    if (list != null) {
                        // "this.behaviour" is automatically provided by StockCheckingBlockEntity
                        if (!this.behaviour.freqId.equals(list.shopNetwork())) {
                            break; // Wrong network! Do nothing.
                        }

                        InventorySummary orderEntries = list.bakeEntries(level, null).getFirst();
                        PackageOrder order = new PackageOrder(orderEntries.getStacksByCount());

                        // Ping the network using the inherited methods
                        this.getAccurateSummary();
                        InventorySummary networkSummary = this.getRecentSummary();

                        boolean inStock = true;
                        for (BigItemStack entry : order.stacks()) {
                            if (networkSummary.getCountOf(entry.stack) < entry.count) {
                                inStock = false;
                                break;
                            }
                        }

                        if (inStock) {
                            currentState = RegisterState.PROCESSING;
                        }
                    }
                }
                break;

            case PROCESSING:
                ItemStack processingPaymentStack = inventory.getStackInSlot(2);
                int processingPaymentSpurs = getSpurValueOfItem(processingPaymentStack);

                if (processingPaymentSpurs >= currentTransactionCost) {
                    int changeOwed = processingPaymentSpurs - currentTransactionCost;

                    // 1. Consume the inputted payment
                    processingPaymentStack.shrink(processingPaymentStack.getCount());

                    // 2. Route the currentTransactionCost to the Owner's Card bank account
                    // (You will hook into the Numismatics bank API here using Slot 0)

                    // 3. Generate the change
                    if (changeOwed > 0) {
                        Coin[] allCoins = Coin.values();

                        // Loop backwards from SUN (index 5) down to SPUR (index 0)
                        for (int i = allCoins.length - 1; i >= 0; i--) {
                            Coin coin = allCoins[i];
                            if (changeOwed <= 0) break;

                            var conversion = coin.convert(changeOwed);
                            int amountOfCoin = conversion.getFirst();

                            if (amountOfCoin > 0) {
                                // Handle stacks larger than 64
                                while (amountOfCoin > 0) {
                                    int stackSize = Math.min(amountOfCoin, 64);
                                    ItemStack changeStack = coin.asStack(stackSize);

                                    // Insert into the change buffer (Slot 3)
                                    inventory.insertItem(3, changeStack, false);
                                    amountOfCoin -= stackSize;
                                }
                                // Update remaining change owed based on the remainder (Second value of the Couple)
                                changeOwed = conversion.getSecond();
                            }
                        }
                    }

                    // 4. Move to fulfillment to get the items from the Create network
                    currentState = RegisterState.FULFILLMENT;
                }
                break;

            case FULFILLMENT:
                ItemStack fulfillListStack = inventory.getStackInSlot(1);
                ShoppingListItem.ShoppingList fulfillList = fulfillListStack.get(AllDataComponents.SHOPPING_LIST);

                if (fulfillList != null) {
                    InventorySummary orderEntries = fulfillList.bakeEntries(level, null).getFirst();
                    PackageOrder order = new PackageOrder(orderEntries.getStacksByCount());
                    String address = ShoppingListItem.getAddress(fulfillListStack);

                    // Broadcast the request using the inherited method
                    this.broadcastPackageRequest(RequestType.PLAYER, order, null, address);

                    AllSoundEvents.STOCK_TICKER_TRADE.playOnServer(level, getBlockPos());
                }

                // Destroy the receipt
                inventory.getStackInSlot(1).shrink(1);

                this.currentTransactionCost = 0;
                currentState = RegisterState.IDLE;
                break;
        }
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        tag.put("Inventory", inventory.serializeNBT(registries));
        tag.putInt("CurrentState", currentState.ordinal());
        tag.putInt("CurrentTransactionCost", currentTransactionCost);
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        inventory.deserializeNBT(registries, tag.getCompound("Inventory"));

        int stateIndex = tag.getInt("CurrentState");
        if (stateIndex >= 0 && stateIndex < RegisterState.values().length) {
            currentState = RegisterState.values()[stateIndex];
        }

        currentTransactionCost = tag.getInt("CurrentTransactionCost");
    }

    private int getSpurValueOfItem(ItemStack stack) {
        if (stack.isEmpty()) return 0;

        for (Coin coin : Coin.values()) {
            if (stack.is(coin.asStack().getItem())) {
                return coin.toSpurs(stack.getCount());
            }
        }
        return 0;
    }
}