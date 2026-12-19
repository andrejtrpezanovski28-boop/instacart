package dev.instacart;

import java.util.function.Predicate;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Insta carting: the moment you release a bow, place a rail and a TNT minecart
 * on the block you are aiming at. Works with every rail type (rail, powered,
 * detector, activator). If you aim at a rail that is already there, it just
 * places the cart on it.
 */
public class InstaCartClient implements ClientModInitializer {

	/** Keep false so it only works in singleplayer / your own integrated server. */
	private static final boolean ALLOW_MULTIPLAYER = false;

	private static boolean wasDrawingBow = false;
	private static int lastSlot = -1;

	@Override
	public void onInitializeClient() {
		ClientTickEvents.END_CLIENT_TICK.register(InstaCartClient::tick);
	}

	private static void tick(Minecraft mc) {
		LocalPlayer player = mc.player;
		Level level = mc.level;
		if (player == null || level == null || mc.gameMode == null) {
			wasDrawingBow = false;
			return;
		}
		if (!ALLOW_MULTIPLAYER && !mc.hasSingleplayerServer()) {
			wasDrawingBow = false;
			return;
		}

		Inventory inv = player.getInventory();
		int slot = inv.getSelectedSlot();
		boolean drawingBow = player.isUsingItem() && player.getUseItem().is(Items.BOW);

		// Release = was drawing last tick, not now, and the hotbar slot did not change
		// (changing slot cancels a draw, which is not a shot).
		boolean released = wasDrawingBow && !drawingBow && slot == lastSlot;

		wasDrawingBow = drawingBow;
		lastSlot = slot;

		if (released) {
			doInstaCart(mc, player, level, inv, slot);
		}
	}

	private static void doInstaCart(Minecraft mc, LocalPlayer player, Level level, Inventory inv, int bowSlot) {
		if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return;
		}

		int cartSlot = findHotbar(inv, s -> s.is(Items.TNT_MINECART));
		if (cartSlot < 0) {
			return;
		}

		BlockPos aimed = hit.getBlockPos();
		BlockState aimedState = level.getBlockState(aimed);

		BlockPos railPos;
		if (aimedState.getBlock() instanceof BaseRailBlock) {
			// Already a rail: only the cart is needed.
			railPos = aimed;
		} else {
			railPos = aimed.above();
			int railSlot = findHotbar(inv, InstaCartClient::isRailItem);
			if (railSlot < 0) {
				return;
			}
			if (!level.getBlockState(railPos).canBeReplaced()) {
				return;
			}
			BlockItem railItem = (BlockItem) inv.getItem(railSlot).getItem();
			if (!railItem.getBlock().defaultBlockState().canSurvive(level, railPos)) {
				return;
			}

			// Place the rail on top of the aimed block.
			Vec3 top = new Vec3(aimed.getX() + 0.5, aimed.getY() + 1.0, aimed.getZ() + 0.5);
			BlockHitResult railHit = new BlockHitResult(top, Direction.UP, aimed, false);
			inv.setSelectedSlot(railSlot);
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, railHit);
		}

		// Place the TNT minecart on the rail.
		Vec3 onRail = new Vec3(railPos.getX() + 0.5, railPos.getY() + 0.0625, railPos.getZ() + 0.5);
		BlockHitResult cartHit = new BlockHitResult(onRail, Direction.UP, railPos, false);
		inv.setSelectedSlot(cartSlot);
		mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, cartHit);

		// Back to the bow.
		inv.setSelectedSlot(bowSlot);
		lastSlot = bowSlot;
	}

	/** Any item that places a rail block: rail, powered, detector, activator. */
	private static boolean isRailItem(ItemStack stack) {
		return stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof BaseRailBlock;
	}

	private static int findHotbar(Inventory inv, Predicate<ItemStack> match) {
		for (int i = 0; i < 9; i++) {
			if (match.test(inv.getItem(i))) {
				return i;
			}
		}
		return -1;
	}
}
