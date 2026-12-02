package dev.vy.betterpv.client.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class ProfileScaleSliderTest {
	private static final float EPSILON = 0.0001F;

	@Test
	public void usesInputConstantsForPrimaryAndResetButtons() {
		assertTrue(ProfileScaleSlider.isPrimaryButton(InputConstants.MOUSE_BUTTON_LEFT));
		assertTrue(ProfileScaleSlider.isResetButton(InputConstants.MOUSE_BUTTON_RIGHT));
		assertFalse(ProfileScaleSlider.isPrimaryButton(InputConstants.MOUSE_BUTTON_RIGHT));
		assertFalse(ProfileScaleSlider.isResetButton(InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(ProfileScaleSlider.isPrimaryButton(InputConstants.MOUSE_BUTTON_MIDDLE));
		assertFalse(ProfileScaleSlider.isResetButton(InputConstants.MOUSE_BUTTON_MIDDLE));
	}

	@Test
	public void leftClickDragsAndReleaseEndsDrag() {
		ProfileScaleSlider slider = sliderAt(960, 540);
		AtomicInteger percent = new AtomicInteger(100);
		slider.scalePercentSetter = percent::set;
		ProfileScaleSlider.Position position = ProfileScaleSlider.position(960, 540);

		assertTrue(slider.mouseClicked(position.x() + ProfileScaleSlider.WIDTH / 3.0, position.y(), InputConstants.MOUSE_BUTTON_LEFT));
		assertTrue(slider.dragging());
		assertEquals(100, percent.get());

		assertTrue(slider.mouseDragged(position.x() + ProfileScaleSlider.WIDTH));
		assertEquals(150, percent.get());
		assertTrue(slider.dragging());

		assertTrue(slider.mouseReleased(InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(slider.dragging());
		assertFalse(slider.mouseDragged(position.x()));
	}

	@Test
	public void rightClickResetsToOneHundredWithoutStartingDrag() {
		ProfileScaleSlider slider = sliderAt(960, 540);
		AtomicInteger percent = new AtomicInteger(125);
		slider.scalePercentSetter = percent::set;
		ProfileScaleSlider.Position position = ProfileScaleSlider.position(960, 540);

		assertTrue(slider.mouseClicked(position.x() + 10, position.y(), InputConstants.MOUSE_BUTTON_RIGHT));
		assertEquals(100, percent.get());
		assertFalse(slider.dragging());
	}

	@Test
	public void ignoresClicksOutsideTheHitbox() {
		ProfileScaleSlider slider = sliderAt(960, 540);
		AtomicInteger percent = new AtomicInteger(100);
		slider.scalePercentSetter = percent::set;
		ProfileScaleSlider.Position position = ProfileScaleSlider.position(960, 540);

		assertFalse(slider.mouseClicked(position.x() - ProfileScaleSlider.HIT_PAD - 1, position.y(), InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(slider.mouseClicked(position.x() + ProfileScaleSlider.WIDTH + ProfileScaleSlider.HIT_PAD + 1, position.y(), InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(slider.mouseClicked(position.x(), position.y() - ProfileScaleSlider.HIT_PAD - 1, InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(slider.dragging());
		assertEquals(100, percent.get());
	}

	@Test
	public void hitDetectionMatchesDrawnSliderAcrossGuiScalesAndResolutions() {
		int[][] framebuffers = {
			{1280, 720},
			{1920, 1080},
			{2560, 1440},
			{3840, 2160}
		};
		for (int[] framebuffer : framebuffers) {
			for (int guiScale = 1; guiScale <= 4; guiScale++) {
				int screenWidth = Math.max(1, framebuffer[0] / guiScale);
				int screenHeight = Math.max(1, framebuffer[1] / guiScale);
				ProfileViewerScale.Viewport sliderViewport = ProfileViewerScale.viewport(
					screenWidth, screenHeight, framebuffer[0], framebuffer[1], guiScale, 100, null
				);
				ProfileScaleSlider slider = sliderAt(sliderViewport.virtualWidth(), sliderViewport.virtualHeight());
				ProfileScaleSlider.Position position = ProfileScaleSlider.position(
					sliderViewport.virtualWidth(), sliderViewport.virtualHeight()
				);

				double screenX = sliderViewport.toScreenX(position.x() + ProfileScaleSlider.WIDTH / 2.0F);
				double screenY = sliderViewport.toScreenY(position.y() + ProfileScaleSlider.HEIGHT / 2.0F);
				double virtualX = sliderViewport.toVirtualX(screenX);
				double virtualY = sliderViewport.toVirtualY(screenY);

				assertEquals(position.x() + ProfileScaleSlider.WIDTH / 2.0F, virtualX, EPSILON);
				assertEquals(position.y() + ProfileScaleSlider.HEIGHT / 2.0F, virtualY, EPSILON);
				assertTrue(
					"guiScale=" + guiScale + " fb=" + framebuffer[0] + "x" + framebuffer[1],
					slider.hits(virtualX, virtualY)
				);
				assertFalse(slider.hits(virtualX, virtualY - ProfileScaleSlider.HIT_PAD - ProfileScaleSlider.HEIGHT - 1));
			}
		}
	}

	@Test
	public void dragUpdatesContinuouslyAcrossTheTrack() {
		ProfileScaleSlider slider = sliderAt(400, 225);
		AtomicInteger percent = new AtomicInteger(100);
		slider.scalePercentSetter = percent::set;
		ProfileScaleSlider.Position position = ProfileScaleSlider.position(400, 225);

		assertTrue(slider.mouseClicked(position.x(), position.y(), InputConstants.MOUSE_BUTTON_LEFT));
		assertEquals(75, percent.get());
		assertTrue(slider.mouseDragged(position.x() + ProfileScaleSlider.WIDTH / 3.0));
		assertEquals(100, percent.get());
		assertTrue(slider.mouseDragged(position.x() + ProfileScaleSlider.WIDTH * 2.0 / 3.0));
		assertEquals(125, percent.get());
		assertTrue(slider.mouseDragged(position.x() + ProfileScaleSlider.WIDTH));
		assertEquals(150, percent.get());
		assertTrue(slider.mouseReleased(InputConstants.MOUSE_BUTTON_LEFT));
		assertFalse(slider.dragging());
	}

	private static ProfileScaleSlider sliderAt(int width, int height) {
		ProfileScaleSlider slider = new ProfileScaleSlider();
		slider.layoutViewport(width, height);
		return slider;
	}
}
