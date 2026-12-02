package dev.vy.betterpv.client.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Optional;
import org.junit.Test;

public class CrimsonAbiphoneContactsTest {
	@Test
	public void includesActiveContactsMissingFromContactData() {
		JsonObject member = JsonParser.parseString("""
			{
			  "nether_island_player_data": {
			    "abiphone": {
			      "active_contacts": ["aranya", "igrupan", "maddox_the_slayer"],
			      "contact_data": {
			        "maddox_the_slayer": {
			          "talked_to": true,
			          "completed_quest": true,
			          "incoming_calls_count": 2
			        }
			      }
			    }
			  }
			}
			""").getAsJsonObject();

		CrimsonSnapshot snap = CrimsonSnapshot.fromMember(member);
		assertEquals(3, snap.abiphoneActive());
		assertEquals(3, snap.abiphoneContacts().size());
		assertTrue(hasActive(snap, "aranya"));
		assertTrue(hasActive(snap, "igrupan"));
		assertTrue(hasActive(snap, "maddox_the_slayer"));
		assertEquals(1, snap.abiphoneQuestsDone());
	}

	@Test
	public void emptyContactDataStillListsActiveContacts() {
		JsonObject member = JsonParser.parseString("""
			{
			  "nether_island_player_data": {
			    "abiphone": {
			      "active_contacts": ["sirih", "suus"]
			    }
			  }
			}
			""").getAsJsonObject();

		CrimsonSnapshot snap = CrimsonSnapshot.fromMember(member);
		assertEquals(2, snap.abiphoneContacts().size());
		assertTrue(hasActive(snap, "sirih"));
		assertTrue(hasActive(snap, "suus"));
	}

	@Test
	public void inactiveContactDataRowsStayInactive() {
		JsonObject member = JsonParser.parseString("""
			{
			  "nether_island_player_data": {
			    "abiphone": {
			      "active_contacts": ["aranya"],
			      "contact_data": {
			        "pablo": { "talked_to": true }
			      }
			    }
			  }
			}
			""").getAsJsonObject();

		CrimsonSnapshot snap = CrimsonSnapshot.fromMember(member);
		Optional<CrimsonSnapshot.AbiphoneContact> pablo = snap.abiphoneContacts().stream()
			.filter(c -> "pablo".equalsIgnoreCase(c.id()))
			.findFirst();
		assertTrue(pablo.isPresent());
		assertFalse(pablo.get().active());
		assertTrue(hasActive(snap, "aranya"));
	}

	private static boolean hasActive(CrimsonSnapshot snap, String id) {
		return snap.abiphoneContacts().stream()
			.anyMatch(c -> id.equalsIgnoreCase(c.id()) && c.active());
	}
}
