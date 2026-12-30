package io.github.sn4rmy.lumaris.entity;

import net.minecraft.world.item.Item;
import org.jspecify.annotations.Nullable;

/** The game's render state of an item, which by itself does not say what item it is. */
public interface ItemOwned {
	void lumaris$item(@Nullable Item item);
}
