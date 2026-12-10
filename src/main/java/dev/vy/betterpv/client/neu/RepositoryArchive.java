package dev.vy.betterpv.client.neu;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

final class RepositoryArchive {
	private static final Pattern WINDOWS_UNSAFE = Pattern.compile("[<>:\"|?*\\\\\\p{Cntrl}]");
	private static final Pattern WINDOWS_DEVICE = Pattern.compile(
		"(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");

	private record Destination(String name, boolean directory) {}

	private RepositoryArchive() {}

	static void extract(Path archive, Path destination, Predicate<String> include, long maxBytes, int maxEntries)
		throws IOException {
		extract(archive, destination, include, maxBytes, maxEntries, Math.min(maxBytes, 4L * 1024 * 1024));
	}

	static void extract(Path archive, Path destination, Predicate<String> include, long maxBytes, int maxEntries,
		long maxFileBytes) throws IOException {
		try (ZipFile zip = new ZipFile(archive.toFile())) {
			if (zip.size() > maxEntries) throw new IOException("Repository archive has too many entries");
			var destinations = new HashMap<String, Destination>();
			var explicit = new HashSet<String>();
			long remaining = maxBytes;
			var entries = zip.entries();
			while (entries.hasMoreElements()) {
				var entry = entries.nextElement();
				String name = entry.getName();
				String path = entry.isDirectory() ? name.substring(0, name.length() - 1) : name;
				resolve(destination, path);
				if (!include.test(name)) continue;
				register(destinations, explicit, path, entry.isDirectory());
				if (!entry.isDirectory()) {
					long size = entry.getSize();
					if (size < 0 || size > maxFileBytes || size > remaining) {
						throw new IOException("Repository extraction exceeds its size limit");
					}
					remaining -= size;
				}
			}

			Path parent = destination.toAbsolutePath().normalize().getParent();
			if (parent == null || !isPlainDirectory(parent)) throw new IOException("Unsafe extraction parent directory");
			if (Files.notExists(destination, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(destination);
			if (!isPlainDirectory(destination)) throw new IOException("Unsafe extraction directory");
			try (var children = Files.list(destination)) {
				if (children.findAny().isPresent()) throw new IOException("Extraction directory must be empty");
			}
			byte[] buffer = new byte[16 * 1024];
			CRC32 checksum = new CRC32();
			remaining = maxBytes;
			entries = zip.entries();
			while (entries.hasMoreElements()) {
				var entry = entries.nextElement();
				String name = entry.getName();
				if (!include.test(name)) continue;
				Path target = resolve(destination, entry.isDirectory() ? name.substring(0, name.length() - 1) : name);
				if (entry.isDirectory()) {
					Files.createDirectories(target);
					continue;
				}
				Files.createDirectories(target.getParent());
				long current = 0;
				checksum.reset();
				// Archive metadata never creates links. Write exclusively to a new regular file.
				try (var input = zip.getInputStream(entry);
					 var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
					for (int read; (read = input.read(buffer)) != -1;) {
						remaining -= read;
						current += read;
						if (remaining < 0 || current > maxFileBytes || current > entry.getSize()) {
							throw new IOException("Repository extraction exceeds its size limit");
						}
						checksum.update(buffer, 0, read);
						output.write(buffer, 0, read);
					}
				}
				if (current != entry.getSize() || checksum.getValue() != entry.getCrc()) {
					throw new IOException("Repository entry integrity mismatch");
				}
			}
		}
	}

	private static void register(HashMap<String, Destination> destinations, Set<String> explicit, String path,
		boolean directory) throws IOException {
		if (!explicit.add(path.toLowerCase(Locale.ROOT))) throw new IOException("Duplicate archive destination");
		recordDestination(destinations, path, directory);
		for (int end = path.lastIndexOf('/'); end >= 0; end = path.lastIndexOf('/', end - 1)) {
			recordDestination(destinations, path.substring(0, end), true);
		}
	}

	private static void recordDestination(HashMap<String, Destination> destinations, String path, boolean directory)
		throws IOException {
		Destination current = new Destination(path, directory);
		Destination previous = destinations.putIfAbsent(path.toLowerCase(Locale.ROOT), current);
		if (previous != null && !previous.equals(current)) throw new IOException("Conflicting archive destination");
	}

	static Path resolve(Path root, String name) throws IOException {
		try {
			if (name.isBlank() || WINDOWS_UNSAFE.matcher(name).find()) throw invalidPath();
			for (String part : name.split("/", -1)) {
				if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")
					|| WINDOWS_DEVICE.matcher(part).matches()) throw invalidPath();
			}
			Path absoluteRoot = root.toAbsolutePath().normalize();
			Path path = absoluteRoot.resolve(name).normalize();
			if (!path.startsWith(absoluteRoot) || path.equals(absoluteRoot)) throw invalidPath();
			return path;
		} catch (InvalidPathException invalid) {
			throw invalidPath();
		}
	}

	static boolean isPlainDirectory(Path path) throws IOException {
		return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
			&& path.toRealPath().equals(path.toAbsolutePath().normalize());
	}

	static Path regularFile(Path root, String name) throws IOException {
		Path path = resolve(root, name);
		return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().equals(path) ? path : null;
	}

	private static IOException invalidPath() {
		return new IOException("Invalid repository asset path");
	}
}
