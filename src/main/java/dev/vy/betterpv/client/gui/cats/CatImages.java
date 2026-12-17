package dev.vy.betterpv.client.gui.cats;

import static dev.vy.betterpv.client.gui.cats.CatInvasionSettings.*;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.w3c.dom.Node;

final class CatImages {
	private CatImages() {}

	// The pixels are in NativeImage's ABGR order. Each timeline entry owns one frame.
	record Clip(int width, int height, int[][] frames, int[] startsMs, int durationMs, int plays, int[] terminal) {
		int[] frameAt(long elapsedMs) {
			if (elapsedMs <= 0) return frames[0];
			if (plays > 0 && elapsedMs >= (long) durationMs * plays) {
				if (elapsedMs < MIN_FRAME_INTERVAL_MS) return frames[0];
				return terminal == null ? frames[frames.length - 1] : terminal;
			}
			if (frames.length == 1) return frames[0];
			int index = Arrays.binarySearch(startsMs, (int) (elapsedMs % durationMs));
			return frames[index >= 0 ? index : -index - 2];
		}

		long bytes() {
			return (long) width * height * Integer.BYTES * (frames.length + (terminal == null ? 0 : 1));
		}
	}

	static void validateHeader(byte[] bytes, boolean finale) throws IOException {
		try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) throw new IOException("Unknown image type");
			ImageReader reader = readers.next();
			try {
				reader.setInput(input, false, true);
				int max = finale ? MAX_FINALE_DIMENSION : MAX_SOURCE_DIMENSION;
				if (Math.max(reader.getWidth(0), reader.getHeight(0)) > max) throw new IOException("Oversized image");
				if (reader.getFormatName().equalsIgnoreCase("gif")) {
					int width = Byte.toUnsignedInt(bytes[6]) + 256 * Byte.toUnsignedInt(bytes[7]);
					int height = Byte.toUnsignedInt(bytes[8]) + 256 * Byte.toUnsignedInt(bytes[9]);
					checkCanvas(width, height);
					frameCount(reader, width, height);
				}
			} finally {
				reader.dispose();
			}
		}
	}

	private static void checkCanvas(int width, int height) throws IOException {
		if (width < 1 || height < 1 || Math.max(width, height) > MAX_SOURCE_DIMENSION
			|| (long) width * height > MAX_SOURCE_GIF_PIXELS) throw new IOException("GIF exceeds canvas limit");
	}

	private static int frameCount(ImageReader reader, int width, int height) throws IOException {
		int limit = (int) Math.min(MAX_SOURCE_FRAMES, MAX_GIF_WORK / ((long) width * height));
		// Probe only up to the first forbidden index before asking ImageIO to count all images.
		try {
			reader.getWidth(limit);
			throw new IOException("GIF exceeds pixel workload or frame limit");
		} catch (IndexOutOfBoundsException withinLimit) {
			int count = reader.getNumImages(true);
			if (count < 1 || count > limit) throw new IOException("Invalid GIF count");
			return count;
		}
	}

	static Clip finale(Path path) throws IOException {
		if (Files.size(path) > MAX_FILE_BYTES) throw new IOException("Finale exceeds size limit");
		try (var input = new FileImageInputStream(path.toFile())) {
			var reader = ImageIO.getImageReadersByFormatName("png").next();
			try {
				reader.setInput(input, true, true);
				int width = reader.getWidth(0);
				int height = reader.getHeight(0);
				if (Math.max(width, height) > MAX_FINALE_DIMENSION) throw new IOException("Oversized finale");
				int[] original = pixels(reader.read(0), canvas(width, height), null);
				return new Clip(width, height, new int[][] {original}, new int[] {0}, 1, 1, null);
			} finally {
				reader.dispose();
			}
		}
	}

	static Clip decode(Path path, long budget) throws IOException, InterruptedException {
		if (Files.size(path) > MAX_FILE_BYTES) throw new IOException("Image exceeds file size limit");
		try (var input = new FileImageInputStream(path.toFile())) {
			var readers = ImageIO.getImageReaders(input);
			if (!readers.hasNext()) throw new IOException("Unrecognized image format");
			ImageReader reader = readers.next();
			try {
				reader.setInput(input, false, !reader.getFormatName().equalsIgnoreCase("gif"));
				return switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
					case "gif" -> gif(reader, budget);
					case "jpeg", "png" -> still(reader);
					default -> throw new IOException("Unsupported image format");
				};
			} finally {
				reader.dispose();
			}
		}
	}

	private static Clip still(ImageReader reader) throws IOException {
		int width = reader.getWidth(0);
		int height = reader.getHeight(0);
		int longest = Math.max(width, height);
		if (longest > MAX_SOURCE_DIMENSION) throw new IOException("Static image exceeds dimension limit");
		double scale = Math.min(1, MAX_DIMENSION / (double) longest);
		var scaled = canvas(scaledSize(width, scale), scaledSize(height, scale));
		return new Clip(scaled.getWidth(), scaled.getHeight(), new int[][] { pixels(reader.read(0), scaled, null) },
			new int[] {0}, 1, 1, null);
	}

	private static Clip gif(ImageReader reader, long budget) throws IOException, InterruptedException {
		Node stream = tree(reader.getStreamMetadata());
		Node screen = child(stream, "LogicalScreenDescriptor");
		int width = integer(screen, "logicalScreenWidth");
		int height = integer(screen, "logicalScreenHeight");
		checkCanvas(width, height);
		int count = frameCount(reader, width, height);
		var metadata = new GifFrame[count];
		int duration = 0;
		int plays = 1;
		for (int i = 0; i < count; i++) {
			checkInterrupted();
			Node image = tree(reader.getImageMetadata(i));
			metadata[i] = GifFrame.read(image, width, height);
			duration += metadata[i].delayMs();
			plays = readPlays(image, plays);
		}

		int maxFrames = Math.max(1, Math.min(count, duration / MIN_FRAME_INTERVAL_MS));
		boolean keepTerminal = plays > 0 && count > 1;
		int allocatedFrames = Math.min(count, maxFrames + (keepTerminal ? 1 : 0));
		double scale = Math.min(1, MAX_DIMENSION / (double) Math.max(width, height));
		scale = Math.min(scale, Math.sqrt(budget / ((double) width * height * Integer.BYTES * allocatedFrames)));
		BufferedImage scaled = canvas(scaledSize(width, scale), scaledSize(height, scale));
		if ((long) scaled.getWidth() * scaled.getHeight() * Integer.BYTES * allocatedFrames > budget) {
			throw new IOException("GIF exceeds decoded frame budget");
		}

		Node palette = child(stream, "GlobalColorTable");
		int bgIndex = palette == null ? -1 : integer(palette, "backgroundColorIndex");
		Color background = backgroundColor(palette, bgIndex);
		var composite = canvas(width, height);
		BufferedImage previous = null;
		var frames = new ArrayList<int[]>(maxFrames);
		var starts = new int[maxFrames];
		var scratch = new int[scaled.getWidth() * scaled.getHeight()];
		int[] terminal = null;
		Graphics2D graphics = composite.createGraphics();
		try {
			fill(graphics, 0, 0, width, height, metadata[0].background(background, bgIndex));
			int elapsed = 0;
			int lastSample = -MIN_FRAME_INTERVAL_MS;
			for (int i = 0; i < count; i++) {
				checkInterrupted();
				GifFrame frame = metadata[i];
				if (frame.disposal().equals("restoreToPrevious")) {
					if (previous == null) previous = canvas(width, height);
					copy(composite, previous);
				}
				graphics.drawImage(reader.read(i), frame.x(), frame.y(), null);
				// Composite all source frames, even those skipped by the playback-rate cap.
				boolean sample = i == 0
					|| elapsed - lastSample >= MIN_FRAME_INTERVAL_MS && duration - elapsed >= MIN_FRAME_INTERVAL_MS;
				boolean terminalFrame = keepTerminal && i == count - 1;
				if (sample || terminalFrame) {
					pixels(composite, scaled, scratch);
					if (frames.isEmpty() || !Arrays.equals(frames.getLast(), scratch)) {
						if (sample) {
							starts[frames.size()] = elapsed;
							frames.add(scratch.clone());
							lastSample = elapsed;
						} else {
							terminal = scratch;
						}
					}
				}
				switch (frame.disposal()) {
					case "restoreToBackgroundColor" ->
						fill(graphics, frame.x(), frame.y(), frame.width(), frame.height(), frame.background(background, bgIndex));
					case "restoreToPrevious" -> {
						graphics.setComposite(AlphaComposite.Src);
						graphics.drawImage(previous, 0, 0, null);
						graphics.setComposite(AlphaComposite.SrcOver);
					}
					default -> { }
				}
				elapsed += frame.delayMs();
			}
		} finally {
			graphics.dispose();
		}
		return new Clip(scaled.getWidth(), scaled.getHeight(), frames.toArray(int[][]::new),
			Arrays.copyOf(starts, frames.size()), duration, plays, terminal);
	}

	private record GifFrame(int x, int y, int width, int height, int delayMs, String disposal, int transparentIndex) {
		static GifFrame read(Node image, int canvasWidth, int canvasHeight) throws IOException {
			Node descriptor = child(image, "ImageDescriptor");
			int x = integer(descriptor, "imageLeftPosition");
			int y = integer(descriptor, "imageTopPosition");
			int width = integer(descriptor, "imageWidth");
			int height = integer(descriptor, "imageHeight");
			if (x + width > canvasWidth || y + height > canvasHeight) throw new IOException("GIF frame outside canvas");
			Node control = child(image, "GraphicControlExtension");
			int delay = control == null ? 0 : 10 * integer(control, "delayTime");
			String disposal = control == null ? "none" : attribute(control, "disposalMethod");
			int transparentIndex = control != null && attribute(control, "transparentColorFlag").equalsIgnoreCase("true")
				? integer(control, "transparentColorIndex") : -1;
			return new GifFrame(x, y, width, height, delay == 0 ? DEFAULT_DELAY_MS : delay, disposal, transparentIndex);
		}

		Color background(Color global, int backgroundIndex) {
			return transparentIndex == backgroundIndex ? null : global;
		}
	}

	private static int readPlays(Node image, int fallback) {
		Node extensions = child(image, "ApplicationExtensions");
		if (extensions == null) return fallback;
		for (Node node = extensions.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node instanceof IIOMetadataNode app && app.getNodeName().equals("ApplicationExtension")
				&& ((app.getAttribute("applicationID").equals("NETSCAPE") && app.getAttribute("authenticationCode").equals("2.0"))
					|| (app.getAttribute("applicationID").equals("ANIMEXTS") && app.getAttribute("authenticationCode").equals("1.0")))
				&& app.getUserObject() instanceof byte[] data && data.length >= 3 && data[0] == 1) {
				int repeats = Byte.toUnsignedInt(data[1]) | Byte.toUnsignedInt(data[2]) << 8;
				return repeats == 0 ? 0 : repeats + 1;
			}
		}
		return fallback;
	}

	private static Color backgroundColor(Node palette, int index) {
		if (palette == null) return null;
		for (Node entry = palette.getFirstChild(); entry != null; entry = entry.getNextSibling()) {
			if (integer(entry, "index") == index) {
				return new Color(integer(entry, "red"), integer(entry, "green"), integer(entry, "blue"));
			}
		}
		return null;
	}

	private static void fill(Graphics2D graphics, int x, int y, int width, int height, Color color) {
		graphics.setComposite(color == null ? AlphaComposite.Clear : AlphaComposite.Src);
		if (color != null) graphics.setColor(color);
		graphics.fillRect(x, y, width, height);
		graphics.setComposite(AlphaComposite.SrcOver);
	}

	private static void copy(BufferedImage source, BufferedImage target) {
		Graphics2D graphics = target.createGraphics();
		try {
			graphics.setComposite(AlphaComposite.Src);
			graphics.drawImage(source, 0, 0, target.getWidth(), target.getHeight(), null);
		} finally {
			graphics.dispose();
		}
	}

	private static int[] pixels(BufferedImage source, BufferedImage target, int[] reuse) {
		Graphics2D graphics = target.createGraphics();
		try {
			graphics.setComposite(AlphaComposite.Src);
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
			graphics.drawImage(source, 0, 0, target.getWidth(), target.getHeight(), null);
		} finally {
			graphics.dispose();
		}
		int[] pixels = target.getRGB(0, 0, target.getWidth(), target.getHeight(), reuse, 0, target.getWidth());
		for (int i = 0; i < pixels.length; i++) {
			int argb = pixels[i];
			pixels[i] = (argb & 0xff00ff00) | (argb >>> 16 & 0xff) | (argb & 0xff) << 16;
		}
		return pixels;
	}

	private static BufferedImage canvas(int width, int height) {
		return new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
	}

	private static int scaledSize(int size, double scale) {
		return Math.max(1, (int) (size * scale));
	}

	private static void checkInterrupted() throws InterruptedException {
		if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
	}

	private static Node tree(IIOMetadata metadata) {
		return metadata.getAsTree(metadata.getNativeMetadataFormatName());
	}

	private static Node child(Node parent, String name) {
		for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node.getNodeName().equals(name)) return node;
		}
		return null;
	}

	private static String attribute(Node node, String name) {
		return node.getAttributes().getNamedItem(name).getNodeValue();
	}

	private static int integer(Node node, String name) {
		return Integer.parseInt(attribute(node, name));
	}
}
