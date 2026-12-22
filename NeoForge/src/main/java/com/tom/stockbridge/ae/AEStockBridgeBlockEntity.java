package com.tom.stockbridge.ae;

import org.apache.commons.lang3.mutable.MutableBoolean;

import net.createmod.catnip.data.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.items.ItemHandlerHelper;

import com.simibubi.create.api.packager.InventoryIdentifier;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.packager.IdentifiedInventory;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagingRequest;
import com.simibubi.create.content.logistics.stockTicker.PackageOrderWithCrafts;

import com.tom.stockbridge.util.StockBridgeInventory;

import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.storage.MEStorage;
import appeng.api.storage.StorageHelper;

public class AEStockBridgeBlockEntity extends AbstractAEStockBridgeBlockEntity {
	private StockBridgeInventory inv = new StockBridgeInventory(this);

	public AEStockBridgeBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
	}

	@Override
	public void tick() {
		super.tick();
		if (!level.isClientSide && !inv.isInsertEmpty()) {
			final IGrid grid = this.getMainNode().getGrid();
			if (grid != null) {
				final MEStorage networkInv = grid.getStorageService().getInventory();
				final IEnergyService energySrc = grid.getEnergyService();
				for (int slot = 0;slot < inv.insertW.getSlots();slot++) {
					ItemStack is = inv.insertW.getStackInSlot(slot);
					if (!is.isEmpty()) {
						AEItemKey what = AEItemKey.of(is);
						final int inserted = (int) StorageHelper.poweredInsert(energySrc, networkInv, what,
								is.getCount(), actionSource);
						if (inserted > 0) {
							inv.insertW.extractItem(slot, inserted, false);
						}
					}
				}
			}
		}
	}

	@Override
	public Pair<PackagerBlockEntity, PackagingRequest> processRequest(ItemStack stack, int amount, String address,
			int linkIndex, MutableBoolean finalLink, int orderId, PackageOrderWithCrafts context) {
		final IGrid grid = this.getMainNode().getGrid();
		if (grid == null) return null;
		PackagerBlockEntity packager = getPackager();
		if (packager == null)
			return null;

		final MEStorage networkInv = grid.getStorageService().getInventory();
		final IEnergyService energySrc = grid.getEnergyService();

		var what = AEItemKey.of(stack);
		final long acquired = StorageHelper.poweredExtraction(energySrc, networkInv, what, amount, actionSource, Actionable.SIMULATE);

		if (acquired <= 0) {
			return null;
		}

		return Pair.of(packager,
				PackagingRequest.create(stack, (int) acquired, address, linkIndex, finalLink, 0, orderId, context));
	}

	@Override
	public long insertCraftedItems(ICraftingLink link, AEKey what, long amount, Actionable action) {
		if (what instanceof AEItemKey item) {
			int offered = (int) Math.min(amount, Integer.MAX_VALUE);
			ItemStack is = item.toStack(offered);
			ItemStack i = ItemHandlerHelper.insertItemStacked(inv.extractW, is, action == Actionable.SIMULATE);
			int inserted = offered - i.getCount();
			if (inserted > 0 && action == Actionable.MODULATE) saveChanges();
			return inserted;
		}
		return 0;
	}

	@Override
	public IdentifiedInventory getInvId() {
		return new IdentifiedInventory(new InventoryIdentifier.Single(worldPosition), inv);
	}

	@Override
	public void pull(PackagingRequest packagingRequest) {
		final IGrid grid = this.getMainNode().getGrid();
		if (grid == null) return;
		final MEStorage networkInv = grid.getStorageService().getInventory();
		final IEnergyService energySrc = grid.getEnergyService();

		var what = AEItemKey.of(packagingRequest.item());

		ItemStack rem = ItemHandlerHelper.insertItemStacked(inv.extractW, packagingRequest.item().copyWithCount(packagingRequest.getCount()), true);
		int maxSpace = packagingRequest.getCount() - rem.getCount();
		if (maxSpace < 1)return;

		// Keep one powered operation and let Create decide when to start a new package.
		int stackSize = packagingRequest.item().getMaxStackSize();
		MEStorage source = maxSpace > stackSize && packagingRequest.item().getItem().canFitInsideContainerItems()
				? new PackageSource(networkInv, stackSize) : networkInv;
		long extracted = StorageHelper.poweredExtraction(energySrc, source, what, maxSpace, actionSource);
		if (extracted <= 0) return;
		ItemStack ex = ItemHandlerHelper.insertItemStacked(inv.extractW, packagingRequest.item().copyWithCount((int) extracted), false);
		if (!ex.isEmpty()) {
			networkInv.insert(AEItemKey.of(ex), ex.getCount(), Actionable.MODULATE, actionSource);
		}
		sendPulseNextSync();
		notifyUpdate();
	}

	// Some external inventories simulate the full amount but commit at most one stack.
	// Only retry full stacks. A short read is a shortage, not a reason to poll in a loop.
	private record PackageSource(MEStorage storage, int stackSize) implements MEStorage {
		@Override
		public Component getDescription() {
			return storage.getDescription();
		}

		@Override
		public long extract(AEKey key, long amount, Actionable mode, IActionSource source) {
			long total = storage.extract(key, amount, mode, source);
			if (mode == Actionable.SIMULATE || total != stackSize) return total;
			for (int slot = 1; slot < PackageItem.SLOTS && total < amount; slot++) {
				long requested = Math.min(stackSize, amount - total);
				long received = storage.extract(key, requested, mode, source);
				total += received;
				if (received < requested) break;
			}
			return total;
		}
	}

	@Override
	protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
		super.write(tag, registries, clientPacket);
		if (!clientPacket) {
			tag.put("inv", inv.write(registries));
		}
	}

	@Override
	protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
		super.read(tag, registries, clientPacket);
		if (!clientPacket) {
			inv.read(tag.getCompound("inv"), registries);
		}
	}

	public StockBridgeInventory getInv() {
		return inv;
	}

	@Override
	protected boolean hasInventorySpace() {
		for (int i = 0;i<inv.extractW.getSlots();i++) {
			if (inv.extractW.getStackInSlot(i).isEmpty())
				return true;
		}
		return false;
	}
}
