package com.example.bullettrain.item;

import com.example.bullettrain.catenary.CatenaryStringerManager;
import com.example.bullettrain.registry.ModDataComponents;
import com.george_vi.electroenergetics.content.railway_electrification.catenary.CatenaryHolderBlock;
import com.simibubi.create.content.trains.track.ITrackBlock;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Handheld automatic catenary deployment tool ({@code bullet_train:catenary_stringer}, Phase 3 Stage 3B).
 *
 * <p>Controls:
 * <ul>
 *   <li>Right-click track / curve midpoint ({@code TrackBlockOutline.result}) / existing {@code catenary_holder}:
 *       1st click = Start, 2nd click = Trace &amp; Preview, 3rd click = Confirm &amp; Deploy.</li>
 *   <li>Shift + Right-click while selecting: Cancel selection &amp; clear preview.</li>
 *   <li>Shift + Right-click in air while idle: Open {@code CatenaryStringerConfigScreen} (mode/height/Undo).</li>
 * </ul>
 */
public class CatenaryStringerItem extends Item {

    public CatenaryStringerItem(Properties properties) {
        super(properties.stacksTo(1));
    }

    public static CatenaryStringerState getState(ItemStack stack) {
        CatenaryStringerState state = stack.get(ModDataComponents.CATENARY_STRINGER_STATE.get());
        return state != null ? state : CatenaryStringerState.DEFAULT;
    }

    public static void setState(ItemStack stack, CatenaryStringerState state) {
        stack.set(ModDataComponents.CATENARY_STRINGER_STATE.get(), state != null ? state : CatenaryStringerState.DEFAULT);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return getState(stack).hasSelection();
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        Player player = context.getPlayer();
        if (player == null) {
            return InteractionResult.PASS;
        }
        ItemStack stack = context.getItemInHand();
        CatenaryStringerState state = getState(stack);

        if (player.isShiftKeyDown()) {
            if (state.hasSelection()) {
                if (!level.isClientSide && player instanceof ServerPlayer sp) {
                    CatenaryStringerManager.handleCancelSelection(sp, stack);
                }
                return InteractionResult.sidedSuccess(level.isClientSide);
            }
            if (level.isClientSide) {
                CatenaryStringerUiHook.openConfigScreen(stack);
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }

        BlockPos clickedPos = context.getClickedPos();
        BlockState blockState = level.getBlockState(clickedPos);
        Block block = blockState.getBlock();

        boolean isTrack = block instanceof ITrackBlock;
        boolean isHolder = block instanceof CatenaryHolderBlock;

        if (!isTrack && !isHolder) {
            if (state.hasPreviewPair()) {
                if (!level.isClientSide && level instanceof ServerLevel sl && player instanceof ServerPlayer sp) {
                    CatenaryStringerManager.handleConfirmDeploy(sp, sl, stack);
                }
                return InteractionResult.sidedSuccess(level.isClientSide);
            }
            return InteractionResult.PASS;
        }

        if (!level.isClientSide && level instanceof ServerLevel sl && player instanceof ServerPlayer sp) {
            CatenaryStringerState.AnchorSelection anchor = isHolder
                    ? CatenaryStringerState.AnchorSelection.existingHolder(level.dimension().location(), clickedPos, context.getClickLocation())
                    : CatenaryStringerState.AnchorSelection.trackBlock(level.dimension().location(), clickedPos, context.getClickLocation());
            CatenaryStringerManager.handleAnchorSelection(sp, sl, stack, anchor);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        CatenaryStringerState state = getState(stack);

        if (player.isShiftKeyDown()) {
            if (state.hasSelection()) {
                if (!level.isClientSide && player instanceof ServerPlayer sp) {
                    CatenaryStringerManager.handleCancelSelection(sp, stack);
                }
                return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
            }
            if (level.isClientSide) {
                CatenaryStringerUiHook.openConfigScreen(stack);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }

        if (state.hasPreviewPair()) {
            if (!level.isClientSide && level instanceof ServerLevel sl && player instanceof ServerPlayer sp) {
                CatenaryStringerManager.handleConfirmDeploy(sp, sl, stack);
            }
            return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
        }

        return InteractionResultHolder.pass(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltipComponents, TooltipFlag tooltipFlag) {
        CatenaryStringerState state = getState(stack);
        tooltipComponents.add(Component.translatable(
                "tooltip.bullet_train.stringer.connection",
                Component.translatable("gui.bullet_train.stringer.conn." + state.connectionMode().getSerializedName())
        ).withStyle(ChatFormatting.GRAY));
        tooltipComponents.add(Component.translatable(
                "tooltip.bullet_train.stringer.support",
                Component.translatable("gui.bullet_train.stringer.sup." + state.supportMode().getSerializedName())
        ).withStyle(ChatFormatting.GRAY));
        CatenaryStringerState.WireHeightPreset preset = state.heightPreset();
        tooltipComponents.add(Component.translatable(
                "tooltip.bullet_train.stringer.height",
                preset.formattedMeters(),
                Component.translatable(preset.styleTranslationKey())
        ).withStyle(ChatFormatting.GRAY));
        state.startAnchor().ifPresent(start -> tooltipComponents.add(Component.translatable(
                "tooltip.bullet_train.stringer.start",
                start.anchorPos().toShortString()
        ).withStyle(ChatFormatting.AQUA)));
        tooltipComponents.add(Component.translatable("tooltip.bullet_train.stringer.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
