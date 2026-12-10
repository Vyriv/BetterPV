package dev.vy.betterpv.client.cosmetics;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.PlayerSkin;

public final class BetterPvCosmetics {
	private BetterPvCosmetics() {
	}

	public static void initialize() {
		CosmeticsContentManager.initialize();
		CosmeticRenderer.initialize();
	}

	public static void onResourceReload() { CapeTextureManager.reload(); }

	public static void close() { CapeTextureManager.close(); }

	public static Component styleDisplayName(Component current, GameProfile profile) {
		if (current == null || !NameStyler.hasDisplayProfile(profile)) return current;
		return NameStyler.applyNameplateDisplayDecorations(current);
	}

	public static Component styleTabDisplayName(Component current, GameProfile profile) {
		if (current == null || !NameStyler.hasDisplayProfile(profile)) return current;
		return NameStyler.applyTabDisplayDecorations(current);
	}

	// Hypixel's tab grid uses placeholder profiles, so the owner's name only exists in the line text.
	// Owner profiles are already styled by styleTabDisplayName and must not be decorated twice.
	public static Component styleRenderedTabName(Component current, GameProfile profile) {
		if (current == null || NameStyler.hasDisplayProfile(profile)) return current;
		return NameStyler.applyTabDisplayDecorations(current);
	}

	public static Component styleMatchingNames(Component current) {
		return NameStyler.applyNameplateDecorations(current);
	}

	public static PlayerSkin applyCape(PlayerSkin current, GameProfile profile) {
		return OwnerCape.applyCustomCape(profile, current);
	}
}
