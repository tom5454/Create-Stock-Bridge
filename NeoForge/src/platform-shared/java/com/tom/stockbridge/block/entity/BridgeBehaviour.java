package com.tom.stockbridge.block.entity;

import java.util.List;

import javax.annotation.Nullable;

import org.apache.commons.lang3.mutable.MutableBoolean;

import net.createmod.catnip.data.Pair;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

import com.simibubi.create.Create;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.BigItemStack;
import com.simibubi.create.content.logistics.packager.IdentifiedInventory;
import com.simibubi.create.content.logistics.packager.InventorySummary;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagingRequest;
import com.simibubi.create.content.logistics.packagerLink.LogisticallyLinkedBehaviour;
import com.simibubi.create.content.logistics.packagerLink.LogisticsManager;
import com.simibubi.create.content.logistics.stockTicker.PackageOrderWithCrafts;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;

public class BridgeBehaviour extends LogisticallyLinkedBehaviour {
	public String recipeAddress = "";

	public BridgeBehaviour(SmartBlockEntity be, boolean global) {
		super(be, global);
	}

	@Override
	public InventorySummary getSummary(@Nullable IdentifiedInventory ignoredHandler) {
		if (blockEntity instanceof AbstractStockBridgeBlockEntity plbe) {
			if (ignoredHandler == null || !plbe.getInvId().equals(ignoredHandler))
				return plbe.fetchSummaryFromPackager();
		}
		return InventorySummary.EMPTY;
	}

	@Override
	public Pair<PackagerBlockEntity, PackagingRequest> processRequest(ItemStack stack, int amount, String address,
			int linkIndex, MutableBoolean finalLink, int orderId, @Nullable PackageOrderWithCrafts context,
			@Nullable IdentifiedInventory ignoredHandler) {

		if (blockEntity instanceof AbstractStockBridgeBlockEntity plbe) {
			if (ignoredHandler == null || !plbe.getInvId().equals(ignoredHandler))
				return plbe.processRequest(stack, amount, address, linkIndex, finalLink, orderId, context);
		}

		return null;
	}

	@Override
	public void initialize() {
		super.initialize();
		if (getWorld().isClientSide)
			return;

		if (blockEntity instanceof AbstractStockBridgeBlockEntity plbe)
			Create.LOGISTICS.linkAdded(freqId, getGlobalPos(), plbe.placedBy);
	}

	private GlobalPos getGlobalPos() {
		return GlobalPos.of(getWorld().dimension(), getPos());
	}

	public static int packageCapacity(ItemStack stack) {
		int perSlot = Math.clamp(stack.getMaxStackSize(), 1, 64);
		return stack.getItem().canFitInsideContainerItems() ? PackageItem.SLOTS * perSlot : perSlot;
	}

	public int requestItem(ItemStack stack, int demand) {
		if (!(blockEntity instanceof AbstractStockBridgeBlockEntity bridge) || demand <= 0) return 0;
		var ignored = bridge.getInvId();
		int wanted = Math.min(demand, packageCapacity(stack));
		// Same planning, RESTOCK backpressure and execution as broadcastPackageRequest.
		// Its boolean alone cannot distinguish zero, partial and complete extraction.
		for (int attempt = 0; attempt < 2 && wanted > 0; attempt++) {
			var order = PackageOrderWithCrafts.simple(List.of(new BigItemStack(stack, wanted)));
			var plan = LogisticsManager.findPackagersForRequest(freqId, order, ignored, recipeAddress);
			if (plan.isEmpty()) return 0;
			for (var packager : plan.keySet()) {
				if (packager.isTooBusyFor(RequestType.RESTOCK)) return 0;
			}
			int planned = 0;
			for (PackagingRequest part : plan.values()) {
				if (part.getCount() <= 0 || part.getCount() > wanted - planned
						|| !ItemStack.isSameItemSameComponents(stack, part.item())) return 0;
				planned += part.getCount();
			}
			if (planned < wanted) {
				// Re-plan the smaller order so its final-link flag and context are correct.
				wanted = planned;
				continue;
			}
			// Native packagers subtract actual transfers in place. Save the references before mutation.
			List<PackagingRequest> parts = List.copyOf(plan.values());
			LogisticsManager.performPackageRequests(plan);
			for (PackagingRequest part : parts) planned -= part.getCount();
			return Math.clamp(planned, 0, wanted);
		}
		return 0;
	}

	@Override
	public void writeSafe(CompoundTag tag, HolderLookup.Provider registries) {
		super.writeSafe(tag, registries);
		tag.putString("address", recipeAddress);
	}

	@Override
	public void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
		super.write(tag, registries, clientPacket);
		tag.putString("address", recipeAddress);
	}

	@Override
	public void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
		super.read(tag, registries, clientPacket);
		recipeAddress = tag.getString("address");
	}

	public InventorySummary getItems() {
		if (blockEntity instanceof AbstractStockBridgeBlockEntity plbe) {
			var id = plbe.getInvId();
			InventorySummary summaryOfLinks = new InventorySummary();
			LogisticallyLinkedBehaviour.getAllPresent(freqId, false)
			.forEach(link -> {
				InventorySummary summary = link.getSummary(id);
				if (summary != InventorySummary.EMPTY)
					summaryOfLinks.contributingLinks++;
				summaryOfLinks.add(summary);
			});
			return summaryOfLinks;
		}
		return InventorySummary.EMPTY;
	}
}
