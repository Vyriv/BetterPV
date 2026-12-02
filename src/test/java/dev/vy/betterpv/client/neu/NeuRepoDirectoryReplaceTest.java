package dev.vy.betterpv.client.neu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Windows cannot replace a non-empty directory with Files.move(REPLACE_EXISTING). */
public class NeuRepoDirectoryReplaceTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	@Test
	public void renameAsideThenRenameIntoPlaceBeatsReplaceExisting() throws Exception {
		Path base = temp.newFolder("neu-repo").toPath();
		Path live = base.resolve("repo");
		Path staging = base.resolve("repo.next");
		Path backup = base.resolve("repo.prev");
		Files.createDirectories(live.resolve("items"));
		Files.createDirectories(live.resolve("constants"));
		Files.writeString(live.resolve("constants").resolve("hotmlayout.json"), "{\"v\":1}", StandardCharsets.UTF_8);
		Files.createDirectories(staging.resolve("items"));
		Files.createDirectories(staging.resolve("constants"));
		Files.writeString(staging.resolve("constants").resolve("hotmlayout.json"), "{\"v\":2}", StandardCharsets.UTF_8);

		NeuRepoStore.moveToAbsent(live, backup);
		NeuRepoStore.moveToAbsent(staging, live);
		NeuRepoStore.deleteRecursive(backup);

		assertEquals("{\"v\":2}", Files.readString(live.resolve("constants").resolve("hotmlayout.json")));
		assertFalse(Files.exists(staging));
		assertFalse(Files.exists(backup));
		assertTrue(NeuRepoStore.isValidRepoContent(live));
	}
}
