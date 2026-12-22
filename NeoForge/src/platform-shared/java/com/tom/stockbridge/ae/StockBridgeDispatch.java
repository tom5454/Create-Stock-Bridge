package com.tom.stockbridge.ae;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.world.item.ItemStack;

import com.simibubi.create.content.logistics.packager.InventorySummary;

import com.tom.stockbridge.block.entity.BridgeBehaviour;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;

/** Per bridge. The existing KeyCounter remains the only persistent source of quantities. */
final class StockBridgeDispatch {
	private static final int MAX_WAIT = 200;
	private static final int QUIET_TICKS = 8;
	private static final class Window {
		long first;
		long last;
		Window(long now) { first = last = now; }
	}
	private final Map<AEItemKey, Window> windows = new HashMap<>();
	private long dirtyTick = Long.MIN_VALUE;

	public void reset() {
		windows.clear();
		dirtyTick = Long.MIN_VALUE;
	}

	public void pushed(AbstractAEStockBridgeBlockEntity bridge, AEItemKey key) {
		long now = bridge.getLevel().getGameTime();
		Window window = windows.get(key);
		if (window == null) windows.put(key, new Window(now));
		else window.last = now;
		if (dirtyTick != now) {
			dirtyTick = now;
			bridge.saveChanges();
		}
	}

	// Create's erase removes an entire component variant, regardless of the stack count.
	public static boolean reserve(InventorySummary stock, ItemStack stack, long quantity) {
		if (quantity <= 0 || stock == InventorySummary.EMPTY) return false;
		int count = stock.getCountOf(stack);
		if (count <= 0) return false;
		if (quantity >= count) return stock.erase(stack);
		stock.add(stack, -(int) quantity);
		return true;
	}

	public boolean poll(AbstractAEStockBridgeBlockEntity bridge, KeyCounter queue,
						InventorySummary stock) {
		if (queue.isEmpty()) {
			if (!windows.isEmpty()) reset();
			return false;
		}
		long now = bridge.getLevel().getGameTime();
		List<AEItemKey> ready = null;
		for (var entry : queue) {
			if (!(entry.getKey() instanceof AEItemKey key) || entry.getLongValue() <= 0) continue;
			var stack = key.getReadOnlyStack();
			Window window = windows.get(key);
			// A loaded queue with no timestamp is already eligible. Never reset its timeout on reload.
			if (window != null && entry.getLongValue() < BridgeBehaviour.packageCapacity(stack)
					&& now >= window.last && now - window.last < QUIET_TICKS
					&& now - window.first < MAX_WAIT) continue;
			if (ready == null) ready = new ArrayList<>();
			ready.add(key);
		}

		// Hide queued stock before publishing this poll, including material currently waiting to ship.
		// Keep the unclipped count for dispatch. Create may synchronously call back into the bridge.
		boolean sent = false;
		if (ready != null) {
			for (var key : ready) {
				ItemStack stack = key.toStack();
				int wanted = (int) Math.min(queue.get(key), Math.min(BridgeBehaviour.packageCapacity(stack), stock.getCountOf(stack)));
				if (wanted <= 0) continue;
				int packed = bridge.behaviour.requestItem(stack, wanted);
				if (packed <= 0) continue;
				queue.remove(key, packed);
				reserve(stock, stack, packed);
				sent = true;
				if (queue.get(key) <= 0) windows.remove(key);
				else {
					Window window = windows.get(key);
					if (window != null) window.first = now;
				}
			}
		}
		if (sent) queue.removeZeros();
		for (var entry : queue) {
			if (entry.getKey() instanceof AEItemKey key)
				reserve(stock, key.getReadOnlyStack(), entry.getLongValue());
		}
		return sent;
	}
}
