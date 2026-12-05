package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class PlayerOverlayPolicyTest {
    @Test public void fullscreenReservesNoPanelSpace(){
        assertEquals(0,PlayerOverlayPolicy.reserved(true,58));
        assertEquals(0,PlayerOverlayPolicy.reserved(true,124));
        assertEquals(58,PlayerOverlayPolicy.reserved(false,58));
        assertEquals(124,PlayerOverlayPolicy.reserved(false,124));
    }
    @Test public void singleTapTogglesBothWays(){
        assertTrue(PlayerOverlayPolicy.visibleAfterTap(false));
        assertFalse(PlayerOverlayPolicy.visibleAfterTap(true));
        boolean visible=false;
        for(int i=0;i<4;i++)visible=PlayerOverlayPolicy.visibleAfterTap(visible);
        assertFalse(visible);
    }
    @Test public void hidesOnlyDuringIdleFullscreenPlayback(){
        assertTrue(PlayerOverlayPolicy.canHide(true,true,false));
        assertFalse(PlayerOverlayPolicy.canHide(false,true,false));
        assertFalse(PlayerOverlayPolicy.canHide(true,false,false));
        assertFalse(PlayerOverlayPolicy.canHide(true,true,true));
        assertTrue(PlayerOverlayPolicy.HIDE_DELAY_MS>=3000);
    }
}
