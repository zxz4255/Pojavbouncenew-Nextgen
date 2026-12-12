package net.ccbluex.liquidbounce.injection.mixins.minecraft.render;

import net.ccbluex.liquidbounce.ui.clickgui.nocturne.Gallery;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Keep third-person, world drops, other players and inventory models unchanged. */
@Mixin(ItemModelResolver.class)
public abstract class MixinGalleryItemModel {
    @ModifyVariable(method = "appendItemLayers", at = @At("STORE"), ordinal = 0, require = 0)
    private Identifier liquidbounce$gallery(Identifier original, ItemStackRenderState output, ItemStack stack,
                                            ItemDisplayContext context, Level level, ItemOwner owner, int seed) {
        if (original == null || !context.firstPerson() || !stack.is(ItemTags.SWORDS)) return original;
        Identifier selected = Gallery.selected();
        return selected != null ? selected : original;
    }
}
