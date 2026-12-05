package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class VideoZoomStateTest {
    private static final float E=0.001f;
    private VideoZoomState square(){
        VideoZoomState z=new VideoZoomState();z.resize(400,400,400,400);return z;
    }
    @Test public void focalPointStaysUnderFingers(){
        VideoZoomState z=square();
        z.gesture(2f,300,100,300,100);
        assertEquals(2f,z.scale(),E);
        assertEquals(0.625f,z.centerX(),E);
        assertEquals(0.375f,z.centerY(),E);
        assertEquals(-100f,z.translationX(),E);
        assertEquals(100f,z.translationY(),E);
    }
    @Test public void panAtConstantZoomAndClamp(){
        VideoZoomState z=square();z.gesture(2f,200,200,200,200);
        z.gesture(1f,200,200,280,240);
        assertEquals(2f,z.scale(),E);
        assertEquals(80f,z.translationX(),E);
        assertEquals(40f,z.translationY(),E);
        z.gesture(1f,0,0,9999,9999);
        assertEquals(200f,z.translationX(),E);
        assertEquals(200f,z.translationY(),E);
    }
    @Test public void resetAndBoundScale(){
        VideoZoomState z=square();z.gesture(99f,100,200,100,200);
        assertEquals(5f,z.scale(),E);
        z.gesture(0.01f,0,0,0,0);
        assertEquals(1f,z.scale(),E);
        assertEquals(0f,z.translationX(),E);
        z.reset();assertEquals(0.5f,z.centerY(),E);
    }
    @Test public void letterboxAxisIsCenteredUntilFilled(){
        VideoZoomState z=new VideoZoomState();z.resize(800,400,400,400);
        z.gesture(1.5f,700,100,700,100);
        assertEquals(0f,z.translationX(),E);
        assertTrue(z.translationY()>0);
    }
    @Test public void resizeAndRestoreRetainZoomAndCenter(){
        VideoZoomState z=square();z.gesture(3f,300,100,300,100);
        float x=z.centerX(),y=z.centerY();
        VideoZoomState restored=new VideoZoomState();
        restored.restore(z.scale(),x,y);
        restored.resize(600,600,600,600);
        assertEquals(3f,restored.scale(),E);
        assertEquals(x,restored.centerX(),E);
        assertEquals(y,restored.centerY(),E);
    }
    @Test public void malformedStateAndGestureAreSafe(){
        VideoZoomState z=square();z.restore(Float.NaN,Float.NaN,Float.POSITIVE_INFINITY);
        z.gesture(Float.NaN,0,0,0,0);
        assertEquals(1f,z.scale(),E);
        assertEquals(0f,z.translationY(),E);
    }
}
