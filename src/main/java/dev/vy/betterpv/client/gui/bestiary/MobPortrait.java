package dev.vy.betterpv.client.gui.bestiary;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayerLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Bakes a small static portrait from the installed client model. Runs on the texture worker. */
final class MobPortrait {
	static final int SIZE = 64;
	private static final int INSET = 3;

	record Layer(ModelLayerLocation model, NativeImage image, boolean luminous, boolean translucent) {}
	private record Vertex(float x, float y, float z, float u, float v) {}
	private record Face(Vertex[] vertices, float light, Layer layer) {}

	private MobPortrait() {}

	static NativeImage bake(EntityModelSet models, List<Layer> layers) {
		List<Face> faces = new ArrayList<>();
		PoseStack camera = new PoseStack();
		camera.mulPose(new Matrix4f().rotationX((float) Math.toRadians(18)).rotateY((float) Math.toRadians(-28)));

		float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
		for (Layer layer : layers) {
			models.bakeLayer(layer.model()).visit(camera, (pose, path, index, cube) -> {
				for (var polygon : cube.polygons) {
					Vector3f normal = pose.transformNormal(polygon.normal(), new Vector3f());
					if (normal.z >= 0) continue;
					float light = layer.luminous() ? 1F
						: 0.68F + 0.32F * Math.max(0F, normal.dot(-0.3F, -0.55F, -0.78F));
					Vertex[] vertices = new Vertex[polygon.vertices().length];
					for (int i = 0; i < vertices.length; i++) {
						var v = polygon.vertices()[i];
						Vector3f p = pose.pose().transformPosition(v.worldX(), v.worldY(), v.worldZ(), new Vector3f());
						vertices[i] = new Vertex(p.x, p.y, p.z, v.u(), v.v());
					}
					faces.add(new Face(vertices, light, layer));
				}
			});
		}
		for (Face face : faces) {
			for (Vertex vertex : face.vertices()) {
				minX = Math.min(minX, vertex.x());
				minY = Math.min(minY, vertex.y());
				maxX = Math.max(maxX, vertex.x());
				maxY = Math.max(maxY, vertex.y());
			}
		}
		if (faces.isEmpty() || maxX <= minX || maxY <= minY) return null;
		float scale = (SIZE - INSET * 2) / Math.max(maxX - minX, maxY - minY);
		float offsetX = (SIZE - (maxX + minX) * scale) / 2F;
		float offsetY = (SIZE - (maxY + minY) * scale) / 2F;

		int[] pixels = new int[SIZE * SIZE];
		float[] depth = new float[pixels.length];
		Arrays.fill(depth, Float.POSITIVE_INFINITY);
		int[] overlay = null;
		float[] overlayDepth = null;
		for (Face face : faces) {
			boolean translucent = face.layer().translucent();
			if (translucent && overlay == null) {
				overlay = new int[pixels.length];
				overlayDepth = new float[pixels.length];
				Arrays.fill(overlayDepth, Float.POSITIVE_INFINITY);
			}
			Vertex[] vertices = face.vertices();
			for (int i = 0; i < vertices.length; i++) {
				Vertex v = vertices[i];
				vertices[i] = new Vertex(v.x() * scale + offsetX, v.y() * scale + offsetY, v.z(), v.u(), v.v());
			}
			for (int i = 2; i < vertices.length; i++) {
				rasterize(vertices[0], vertices[i - 1], vertices[i], face, translucent ? overlay : pixels,
					translucent ? overlayDepth : depth);
			}
		}

		NativeImage output = new NativeImage(SIZE, SIZE, true);
		for (int i = 0; i < pixels.length; i++) {
			int pixel = overlay != null && overlayDepth[i] < depth[i] ? over(overlay[i], pixels[i]) : pixels[i];
			output.setPixel(i % SIZE, i / SIZE, pixel);
		}
		return output;
	}

	private static void rasterize(Vertex a, Vertex b, Vertex c, Face face, int[] pixels, float[] depth) {
		float area = edge(a, b, c.x(), c.y());
		if (Math.abs(area) < 0.0001F) return;
		int left = Math.max(0, (int) Math.floor(Math.min(a.x(), Math.min(b.x(), c.x()))));
		int right = Math.min(SIZE - 1, (int) Math.ceil(Math.max(a.x(), Math.max(b.x(), c.x()))));
		int top = Math.max(0, (int) Math.floor(Math.min(a.y(), Math.min(b.y(), c.y()))));
		int bottom = Math.min(SIZE - 1, (int) Math.ceil(Math.max(a.y(), Math.max(b.y(), c.y()))));
		NativeImage image = face.layer().image();
		for (int y = top; y <= bottom; y++) {
			for (int x = left; x <= right; x++) {
				float wa = edge(b, c, x + 0.5F, y + 0.5F) / area;
				float wb = edge(c, a, x + 0.5F, y + 0.5F) / area;
				float wc = 1F - wa - wb;
				if (wa < 0F || wb < 0F || wc < 0F) continue;
				float z = wa * a.z() + wb * b.z() + wc * c.z();
				int i = y * SIZE + x;
				if (z > depth[i] + 0.00001F) continue;
				float u = wa * a.u() + wb * b.u() + wc * c.u();
				float v = wa * a.v() + wb * b.v() + wc * c.v();
				int pixel = image.getPixel(sample(u, image.getWidth()), sample(v, image.getHeight()));
				if ((pixel >>> 24) == 0) continue;
				depth[i] = z;
				pixels[i] = shade(pixel, face.light());
			}
		}
	}

	private static int sample(float uv, int size) {
		return Math.clamp((int) (uv * size), 0, size - 1);
	}

	private static float edge(Vertex a, Vertex b, float x, float y) {
		return (x - a.x()) * (b.y() - a.y()) - (y - a.y()) * (b.x() - a.x());
	}

	private static int shade(int argb, float light) {
		return (argb & 0xFF000000)
			| ((int) ((argb >>> 16 & 255) * light) << 16)
			| ((int) ((argb >>> 8 & 255) * light) << 8)
			| (int) ((argb & 255) * light);
	}

	private static int over(int front, int back) {
		int alpha = front >>> 24;
		if (alpha == 0) return back;
		if ((back >>> 24) == 0 || alpha == 255) return front;
		int inv = 255 - alpha;
		int red = ((front >>> 16 & 255) * alpha + (back >>> 16 & 255) * inv) / 255;
		int green = ((front >>> 8 & 255) * alpha + (back >>> 8 & 255) * inv) / 255;
		int blue = ((front & 255) * alpha + (back & 255) * inv) / 255;
		return 0xFF000000 | red << 16 | green << 8 | blue;
	}
}
