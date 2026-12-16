package dev.vy.betterpv.client.gui.inventories;

import dev.vy.betterpv.client.data.InventorySnapshot;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.equipment.EquipmentAssets;
import net.minecraft.world.item.equipment.Equippable;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

public class SkyBlockArmorDyeTest {
	private static final int PINK = 0xE03080;
	private static final int BLUE = 0x1030F0;

	@BeforeClass
	public static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	public void usesTheMatchingLeatherModelsForAllFourArmorSlots() {
		assertDyeableModels(Items.IRON_HELMET, Items.LEATHER_HELMET, EquipmentSlot.HEAD);
		assertDyeableModels(Items.DIAMOND_CHESTPLATE, Items.LEATHER_CHESTPLATE, EquipmentSlot.CHEST);
		assertDyeableModels(Items.GOLDEN_LEGGINGS, Items.LEATHER_LEGGINGS, EquipmentSlot.LEGS);
		assertDyeableModels(Items.CHAINMAIL_BOOTS, Items.LEATHER_BOOTS, EquipmentSlot.FEET);
	}

	@Test
	public void keepsCosmeticsLoreAndGlintWhenTheIconFallsBackToTheDyeableModel() {
		String id = "TEST_DYE_CHESTPLATE";
		ItemStack base = fixture(Items.DIAMOND_CHESTPLATE, EquipmentSlot.CHEST);
		base.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		ItemStackCache.putBase(id, base);
		CompoundTag attrs = new CompoundTag();
		attrs.putString("dye_item", "DYE_TEST");
		attrs.putString("skin", "TEST_CHESTPLATE_SKIN");
		var slot = new InventorySnapshot.Slot(id, 1, List.of("Fixture lore"), "Fixture Armour", PINK, null, null, attrs, false);
		ItemStack icon = SkyBlockItemFactory.toStack(slot);
		ItemStack drawn = SkyBlockIconRenderer.prepareStack(icon, id, "hypixel_skyblock:item/test", false);
		ItemStack worn = SkyBlockItemFactory.toEquippedStack(slot);

		assertNotSame(icon, drawn);
		assertEquals(icon.get(DataComponents.ITEM_MODEL), drawn.get(DataComponents.ITEM_MODEL));
		assertEquals("Fixture Armour", drawn.getHoverName().getString());
		assertEquals("Fixture lore", drawn.get(DataComponents.LORE).lines().getFirst().getString());
		for (ItemStack stack : List.of(icon, drawn, worn)) {
			assertTrue(stack.hasFoil());
			CompoundTag extra = stack.get(DataComponents.CUSTOM_DATA).copyTag().getCompoundOrEmpty("ExtraAttributes");
			assertEquals(id, extra.getStringOr("id", ""));
			assertEquals("DYE_TEST", extra.getStringOr("dye_item", ""));
			assertEquals("TEST_CHESTPLATE_SKIN", extra.getStringOr("skin", ""));
		}
	}

	@Test
	public void keepsLeatherAndSkullModels() {
		String leatherId = "TEST_DYE_LEATHER_BOOTS";
		String headId = "TEST_DYE_SKULL_HELMET";
		ItemStack leather = fixture(Items.LEATHER_BOOTS, EquipmentSlot.FEET);
		ItemStackCache.putBase(leatherId, leather);
		ItemStackCache.putBase(headId, fixture(Items.PLAYER_HEAD, EquipmentSlot.HEAD));
		String texture = Base64.getEncoder().encodeToString(("{\"textures\":{\"SKIN\":{\"url\":"
			+ "\"http://textures.minecraft.net/texture/" + "a".repeat(64) + "\"}}}").getBytes(StandardCharsets.UTF_8));
		var skull = new InventorySnapshot.Slot(headId, 1, List.of("Fixture lore"), "Skull helmet", PINK, texture, null);
		for (ItemStack stack : List.of(SkyBlockItemFactory.toStack(slot(leatherId, PINK)),
			SkyBlockItemFactory.toEquippedStack(slot(leatherId, PINK)))) {
			assertTrue(stack.is(Items.LEATHER_BOOTS));
			assertEquals(leather.get(DataComponents.ITEM_MODEL), stack.get(DataComponents.ITEM_MODEL));
			assertEquals(new DyedItemColor(PINK), stack.get(DataComponents.DYED_COLOR));
		}
		for (ItemStack stack : List.of(SkyBlockItemFactory.toStack(skull), SkyBlockItemFactory.toEquippedStack(skull))) {
			assertTrue(SkullTextureApplier.isTexturedPlayerHead(stack));
			assertFalse(stack.has(DataComponents.DYED_COLOR));
			assertEquals(BuiltInRegistries.ITEM.getKey(Items.PLAYER_HEAD), stack.get(DataComponents.ITEM_MODEL));
		}
	}

	private static void assertDyeableModels(Item item, Item leatherItem, EquipmentSlot equipmentSlot) {
		String id = "TEST_DYE_" + BuiltInRegistries.ITEM.getKey(item).getPath().toUpperCase(Locale.ROOT);
		ItemStack base = fixture(item, equipmentSlot);
		ItemStackCache.putBase(id, base);
		ItemStack icon = SkyBlockItemFactory.toStack(slot(id, 0xFF000000 | PINK));
		ItemStack worn = SkyBlockItemFactory.toEquippedStack(slot(id, BLUE));
		ItemStack kuudraIcon = SkyBlockItemFactory.iconStack(id, BLUE);
		for (ItemStack stack : List.of(icon, worn, kuudraIcon)) {
			assertTrue(stack.is(item));
			assertEquals(BuiltInRegistries.ITEM.getKey(leatherItem), stack.get(DataComponents.ITEM_MODEL));
			assertEquals(EquipmentAssets.LEATHER, stack.get(DataComponents.EQUIPPABLE).assetId().orElseThrow());
			assertEquals(base.get(DataComponents.EQUIPPABLE).slot(), stack.get(DataComponents.EQUIPPABLE).slot());
		}
		assertEquals(new DyedItemColor(PINK), icon.get(DataComponents.DYED_COLOR));
		assertEquals(new DyedItemColor(BLUE), worn.get(DataComponents.DYED_COLOR));
		assertEquals(new DyedItemColor(BLUE), kuudraIcon.get(DataComponents.DYED_COLOR));
		for (ItemStack stack : List.of(base, SkyBlockItemFactory.toStack(slot(id, null)),
			SkyBlockItemFactory.toEquippedStack(slot(id, null)))) {
			assertTrue(stack.is(item));
			assertFalse(stack.has(DataComponents.DYED_COLOR));
			assertEquals(BuiltInRegistries.ITEM.getKey(item), stack.get(DataComponents.ITEM_MODEL));
			assertNotEquals(EquipmentAssets.LEATHER, stack.get(DataComponents.EQUIPPABLE).assetId().orElseThrow());
		}
	}

	private static ItemStack fixture(Item item, EquipmentSlot slot) {
		var components = DataComponentMap.builder()
			.set(DataComponents.ITEM_MODEL, BuiltInRegistries.ITEM.getKey(item))
			.set(DataComponents.EQUIPPABLE, Equippable.builder(slot)
				.setAsset(LegacyMaterialMap.isLeather(item) ? EquipmentAssets.LEATHER : EquipmentAssets.IRON).build())
			.build();
		return new ItemStack(new Holder.Direct<>(item, components), 1);
	}

	private static InventorySnapshot.Slot slot(String id, Integer dye) {
		return new InventorySnapshot.Slot(id, 1, List.of("Fixture lore"), "Fixture Armour", dye, null, null);
	}
}
