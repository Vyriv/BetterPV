package dev.vy.betterpv.client.dungeons;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import dev.vy.betterpv.client.data.FormatUtil;
import dev.vy.betterpv.client.data.Leveling;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.junit.BeforeClass;
import org.junit.Test;

/** Catacombs / class XP past soft-cap 50 must keep cumulative totals and overflow levels. */
public class CataOverflowTooltipTest {
	private static JsonArray catacombs;

	@BeforeClass
	public static void loadTable() throws Exception {
		try (var in = Objects.requireNonNull(
			CataOverflowTooltipTest.class.getResourceAsStream("/assets/betterpv/data/leveling.json"),
			"leveling.json"
		);
			var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
			catacombs = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("catacombs");
		}
	}

	@Test
	public void tableExtendsWellPastSoftCap() {
		assertTrue(catacombs.size() > CataXpMath.SOFT_CAP);
		assertEquals(200_000_000D, catacombs.get(CataXpMath.SOFT_CAP).getAsDouble(), 0.1D);
	}

	@Test
	public void progressBeyond50UsesTableStepsNotSoftCap() {
		float xpTo55 = xpRequired(55);
		Leveling.Progress progress = Leveling.getLevel(catacombs, xpTo55, catacombs.size(), false);
		assertEquals(55, progress.displayLevel());
		assertFalse(progress.maxed());
		assertEquals(xpTo55, progress.totalXp(), 0.5D);
		String hover = progress.skillHover("Catacombs");
		assertTrue("hover=" + hover, hover.startsWith("Catacombs 55"));
		assertTrue("hover=" + hover, hover.contains("to Level 56"));
	}

	@Test
	public void totalXpIncludesAllOverflowPast50() {
		float xp = xpRequired(50) + 450_000_000F;
		Leveling.Progress progress = Leveling.getLevel(catacombs, xp, catacombs.size(), false);
		assertTrue("level=" + progress.displayLevel(), progress.displayLevel() >= 52);
		assertEquals(xp, (float) progress.totalXp(), 1F);
		assertEquals(FormatUtil.shortXp(xp), FormatUtil.shortXp(progress.totalXp()));
	}

	@Test
	public void classProgressSharesCatacombsOverflowTable() {
		float xp = xpRequired(60);
		// Same call shape as CataXpMath.progress / ProfileDungeonParser for all five classes.
		Leveling.Progress progress = Leveling.getLevel(catacombs, xp, catacombs.size(), false);
		assertEquals(60, progress.displayLevel());
		assertEquals(xp, (float) progress.totalXp(), 1F);
		assertTrue(progress.skillHover("Mage").startsWith("Mage 60"));
		assertTrue(progress.skillHover("Healer").startsWith("Healer 60"));
		assertTrue(progress.skillHover("Berserk").startsWith("Berserk 60"));
		assertTrue(progress.skillHover("Archer").startsWith("Archer 60"));
		assertTrue(progress.skillHover("Tank").startsWith("Tank 60"));
	}

	@Test
	public void pastTableEndKeepsCumulativeTotalAndOverflowLevel() {
		float xpToEnd = xpRequired(catacombs.size());
		float overflowXp = 350_000_000F;
		Leveling.Progress progress = Leveling.getLevel(catacombs, xpToEnd + overflowXp, catacombs.size(), false);
		assertTrue(progress.maxed());
		assertTrue(progress.displayLevel() > catacombs.size());
		assertEquals(xpToEnd + overflowXp, (float) progress.totalXp(), 1F);
		assertTrue(progress.overflowXp() >= overflowXp - 1F);
	}

	private static float xpRequired(int level) {
		double sum = 0D;
		int steps = Math.min(level, catacombs.size());
		for (int i = 0; i < steps; i++) {
			sum += catacombs.get(i).getAsDouble();
		}
		return (float) sum;
	}
}
