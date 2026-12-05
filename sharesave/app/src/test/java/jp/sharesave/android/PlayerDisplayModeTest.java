package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class PlayerDisplayModeTest {
    @Test public void landscapeFullscreenCanActuallyExit(){
        PlayerDisplayMode mode=new PlayerDisplayMode(true);
        assertTrue(mode.fullscreen());
        mode.toggle();
        assertFalse(mode.fullscreen());
        mode.orientationChanged(true);
        assertFalse(mode.fullscreen());
        mode.toggle();
        assertTrue(mode.fullscreen());
    }
    @Test public void backExitsFullscreenInLandscape(){
        PlayerDisplayMode mode=new PlayerDisplayMode(true);
        mode.leaveFullscreen();
        assertFalse(mode.fullscreen());
        mode.orientationChanged(true);
        assertFalse(mode.fullscreen());
    }
    @Test public void newOrientationRestoresAutomaticDefault(){
        PlayerDisplayMode mode=new PlayerDisplayMode(false);
        assertFalse(mode.fullscreen());
        mode.orientationChanged(true);
        assertTrue(mode.fullscreen());
        mode.leaveFullscreen();
        mode.orientationChanged(false);
        mode.orientationChanged(true);
        assertTrue(mode.fullscreen());
    }
    @Test public void manualPortraitAndRestore(){
        PlayerDisplayMode mode=new PlayerDisplayMode(false);
        mode.toggle();
        assertTrue(mode.fullscreen());
        PlayerDisplayMode restored=new PlayerDisplayMode(false);
        restored.restoreOverride(mode.overrideValue());
        assertTrue(restored.fullscreen());
        restored.leaveFullscreen();
        assertFalse(restored.fullscreen());
    }
}
