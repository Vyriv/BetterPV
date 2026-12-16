package dev.vy.betterpv.client.gui.inventories;

import dev.vy.betterpv.client.data.InventorySnapshot;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

public class WornSkullTest {
	private static final Identifier HEAD_MODEL = Identifier.parse("minecraft:player_head");
	private static final String ICON_MODEL = "hypixel_skyblock:item/fixture_icon";
	private static final String SKIN = "TEST_WORN_SKULL_SKIN";
	private static final String TEXTURE = Base64.getEncoder().encodeToString(("{\"textures\":{\"SKIN\":{\"url\":"
		+ "\"http://textures.minecraft.net/texture/" + "a".repeat(64) + "\"}}}").getBytes(StandardCharsets.UTF_8));
	private static boolean boundHeadComponents;

	@BeforeClass
	public static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		try {
			Items.PLAYER_HEAD.components();
		} catch (NullPointerException unbound) {
			Items.PLAYER_HEAD.builtInRegistryHolder().bindComponents(DataComponentMap.builder()
				.set(DataComponents.ITEM_MODEL, HEAD_MODEL).build());
			boundHeadComponents = true;
		}
	}

	@AfterClass
	public static void restoreHeadComponents() {
		if (boundHeadComponents) Items.PLAYER_HEAD.builtInRegistryHolder().bindComponents(null);
	}

	@Test
	public void inventoryAndWornPreviewUseTheLiveTextureWhenTheBaseIsPaper() {
		String id = "TEST_WORN_PAPER_FALLBACK";
		ItemStack base = fixture(Items.PAPER, id);
		base.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		ItemStackCache.rememberItemModel(SKIN, ICON_MODEL);
		InventorySnapshot.Slot slot = slot(id, TEXTURE);
		ItemStack icon = SkyBlockItemFactory.toStack(slot);
		ItemStack worn = SkyBlockItemFactory.toEquippedStack(slot);
		assertTrue(SkullTextureApplier.isTexturedPlayerHead(icon));
		assertTrue(SkullTextureApplier.isTexturedPlayerHead(worn));
		assertEquals(icon.get(DataComponents.PROFILE), worn.get(DataComponents.PROFILE));
		assertEquals(HEAD_MODEL, worn.get(DataComponents.ITEM_MODEL));
		assertTrue(worn.hasFoil());
		CompoundTag extra = worn.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty("ExtraAttributes");
		assertEquals(id, extra.getStringOr("id", ""));
		assertEquals(SKIN, extra.getStringOr("skin", ""));
		assertEquals("DYE_FIXTURE", extra.getStringOr("dye_item", ""));
		assertTrue(base.is(Items.PAPER));
		assertNull(base.get(DataComponents.PROFILE));
	}

	@Test
	public void wornSkullsKeepTheirTextureWithoutTheInventoryModelOverride() {
		String id = "TEST_WORN_EXISTING_SKULL";
		ItemStack base = fixture(Items.PLAYER_HEAD, id);
		base.set(DataComponents.ITEM_MODEL, HEAD_MODEL);
		SkullTextureApplier.applyValue(base, TEXTURE, null);
		ItemStackCache.rememberItemModel(SKIN, ICON_MODEL);
		ItemStack worn = SkyBlockItemFactory.toEquippedStack(slot(id, null));
		assertEquals(base.get(DataComponents.PROFILE), worn.get(DataComponents.PROFILE));
		assertEquals(HEAD_MODEL, worn.get(DataComponents.ITEM_MODEL));
	}

	@Test
	public void preservesRegularHelmetsAndKeepsModelOnlyHeadpiecesOnTheItemPath() {
		String helmetId = "TEST_WORN_IRON_HELMET";
		String fallbackId = "TEST_WORN_MODEL_ONLY_HEADPIECE";
		fixture(Items.IRON_HELMET, helmetId);
		fixture(Items.PAPER, fallbackId);
		ItemStackCache.rememberItemModel(SKIN, ICON_MODEL);

		ItemStack helmet = SkyBlockItemFactory.toEquippedStack(slot(helmetId, TEXTURE));
		assertTrue(helmet.is(Items.IRON_HELMET));
		assertNull(helmet.get(DataComponents.PROFILE));
		assertEquals(Identifier.parse(ICON_MODEL), helmet.get(DataComponents.ITEM_MODEL));

		ItemStack modelOnly = SkyBlockItemFactory.toEquippedStack(slot(fallbackId, null));
		assertTrue(modelOnly.is(Items.PAPER));
		assertEquals(Identifier.parse(ICON_MODEL), modelOnly.get(DataComponents.ITEM_MODEL));
		ItemStack bodyPiece = SkyBlockItemFactory.toEquippedStack(slot(fallbackId, TEXTURE), false);
		assertTrue(bodyPiece.is(Items.PAPER));
		assertNull(bodyPiece.get(DataComponents.PROFILE));
	}

	private static ItemStack fixture(Item item, String id) {
		ItemStack stack = new ItemStack(new Holder.Direct<>(item, DataComponentMap.EMPTY), 1);
		ItemStackCache.putBase(id, stack);
		return stack;
	}

	private static InventorySnapshot.Slot slot(String id, String texture) {
		CompoundTag attrs = new CompoundTag();
		attrs.putString("skin", SKIN);
		attrs.putString("dye_item", "DYE_FIXTURE");
		return new InventorySnapshot.Slot(id, 1, List.of("Fixture lore"), "Fixture headpiece", null, texture, null, attrs, false);
	}
}
