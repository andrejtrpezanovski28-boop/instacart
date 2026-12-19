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
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Insta carting: the moment you release a bow, place a rail and a TNT minecart
 * where the arrow is going to land.
 *
 * Only runs when you look at least a little downward and when a rail, a TNT
 * minecart and a valid spot are all available. Works with every rail type.
 */
public class InstaCartClient implements ClientModInitializer {

	/** Keep false so it only works in singleplayer / your own integrated server. */
	private static final boolean ALLOW_MULTIPLAYER = false;

	/** Looking down this many degrees or more is needed (0 = level, 90 = straight down). */
	private static final float MIN_PITCH = 10.0f;

	private static boolean wasDrawingBow = false;
	private static int lastSlot = -1;
	private static int lastChargeTicks = 0;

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
		int chargeTicks = lastChargeTicks;

		wasDrawingBow = drawingBow;
		lastSlot = slot;
		if (drawingBow) {
			lastChargeTicks = player.getTicksUsingItem();
		}

		if (released) {
			doInstaCart(mc, player, level, inv, slot, chargeTicks);
		}
	}

	private static void doInstaCart(Minecraft mc, LocalPlayer player, Level level, Inventory inv,
			int bowSlot, int chargeTicks) {

		// Looking down enough?
		if (player.getXRot() < MIN_PITCH) {
			return;
		}

		// A bow draw this short does not fire an arrow.
		float power = BowItem.getPowerForTime(chargeTicks);
		if (power < 0.1f) {
			return;
		}

		// Where the arrow will land.
		BlockHitResult landing = predictArrowLanding(player, level, power);
		if (landing == null) {
			return;
		}

		int cartSlot = findHotbar(inv, s -> s.is(Items.TNT_MINECART));
		if (cartSlot < 0) {
			return;
		}

		// Work out which block space the rail goes in.
		BlockPos hitPos = landing.getBlockPos();
		BlockPos railPos;
		Direction face = landing.getDirection();
		if (level.getBlockState(hitPos).getBlock() instanceof BaseRailBlock) {
			railPos = hitPos;
		} else if (face == Direction.UP) {
			railPos = hitPos.above();
		} else if (face == Direction.DOWN) {
			return;
		} else {
			railPos = hitPos.relative(face);
		}

		// Must be within block reach, or the game rejects the placement.
		Vec3 railCenter = Vec3.atCenterOf(railPos);
		if (player.getEyePosition().distanceTo(railCenter) > player.blockInteractionRange() + 0.5) {
			return;
		}

		boolean railAlreadyThere = level.getBlockState(railPos).getBlock() instanceof BaseRailBlock;
		int railSlot = -1;
		if (!railAlreadyThere) {
			railSlot = findHotbar(inv, InstaCartClient::isRailItem);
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
		}

		// Place the rail by clicking the top of the block under it.
		if (!railAlreadyThere) {
			BlockPos support = railPos.below();
			Vec3 top = new Vec3(support.getX() + 0.5, support.getY() + 1.0, support.getZ() + 0.5);
			BlockHitResult railHit = new BlockHitResult(top, Direction.UP, support, false);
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

	/**
	 * Steps an arrow through the air the way the game does (drag 0.99, gravity 0.05
	 * per tick) and returns the first block it touches.
	 */
	private static BlockHitResult predictArrowLanding(LocalPlayer player, Level level, float power) {
		Vec3 eye = player.getEyePosition();
		Vec3 pos = new Vec3(eye.x, eye.y - 0.1, eye.z);

		Vec3 vel = player.getLookAngle().scale(power * 3.0);
		Vec3 move = player.getDeltaMovement();
		vel = vel.add(move.x, player.onGround() ? 0.0 : move.y, move.z);

		for (int i = 0; i < 300; i++) {
			Vec3 next = pos.add(vel);
			BlockHitResult hit = level.clip(new ClipContext(pos, next,
					ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
			if (hit.getType() == HitResult.Type.BLOCK) {
				return hit;
			}
			pos = next;
			vel = vel.scale(0.99).subtract(0.0, 0.05, 0.0);
			if (pos.y < -128.0) {
				break;
			}
		}
		return null;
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
