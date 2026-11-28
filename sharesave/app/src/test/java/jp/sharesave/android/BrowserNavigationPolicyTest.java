package jp.sharesave.android;

import org.junit.Test;
import static org.junit.Assert.*;

public class BrowserNavigationPolicyTest {
    @Test public void allowsSameHostLinksWhenPageLockEnabled(){
        assertEquals(BrowserNavigationPolicy.Decision.OPEN,
            BrowserNavigationPolicy.decide("https://example.org/gallery",
                "https://example.org/photos/image123",true,true,false));
        assertEquals(BrowserNavigationPolicy.Decision.OPEN,
            BrowserNavigationPolicy.decide("https://example.org/gallery",
                "https://example.org/photos/image123",true,false,false));
    }
    @Test public void asksBeforeFollowingUserTappedCrossHostImageLink(){
        assertEquals(BrowserNavigationPolicy.Decision.CONFIRM,
            BrowserNavigationPolicy.decide("https://example.org/gallery",
                "https://video.example.net/watch",true,true,false));
    }
    @Test public void blocksUnsolicitedExternalRedirect(){
        assertEquals(BrowserNavigationPolicy.Decision.BLOCK,
            BrowserNavigationPolicy.decide("https://example.org/gallery",
                "https://ads.example.net/",true,false,false));
        assertEquals(BrowserNavigationPolicy.Decision.BLOCK,
            BrowserNavigationPolicy.decide("https://example.org/gallery",
                "https://ads.example.net/",true,true,true));
    }
    @Test public void rejectsUnsafeSchemesAndAllowsCrossHostWhenUnpinned(){
        assertEquals(BrowserNavigationPolicy.Decision.BLOCK,
            BrowserNavigationPolicy.decide("https://example.org/","javascript:alert(1)",false,true,false));
        assertEquals(BrowserNavigationPolicy.Decision.OPEN,
            BrowserNavigationPolicy.decide("https://example.org/","https://example.net/",false,false,false));
    }
}
