package dev.vy.betterpv.client.texture;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/** One upload with the same format and sampler as DynamicTexture, without retaining CPU pixels. */
final class UploadedTexture extends AbstractTexture {
	private UploadedTexture() {}

	static void register(Minecraft client, Identifier id, NativeImage image) {
		var result = new UploadedTexture();
		boolean registered = false;
		try {
			var device = RenderSystem.getDevice();
			result.texture = device.createTexture(id::toString, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
				GpuFormat.RGBA8_UNORM, image.getWidth(), image.getHeight(), 1, 1);
			result.sampler = RenderSystem.getSamplerCache().getRepeat(FilterMode.NEAREST);
			result.textureView = device.createTextureView(result.texture);
			device.createCommandEncoder().writeToTexture(result.texture, image);
			client.getTextureManager().register(id, result);
			registered = true;
		} finally {
			if (!registered) result.close();
		}
	}
}
