package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class StreamMp4PolicyTest {
    @Test public void onlyAvcAndAacAreSupported(){
        assertTrue(StreamMp4Policy.video("video/avc"));
        assertTrue(StreamMp4Policy.audio("audio/mp4a-latm"));
        assertFalse(StreamMp4Policy.video("video/hevc"));
        assertFalse(StreamMp4Policy.audio("audio/opus"));
        assertFalse(StreamMp4Policy.video(null));
    }
    @Test public void preservesSpaceForOriginalAndPublication(){
        long size=8L*1024*1024*1024;
        long need=2*size+DownloadSafety.RESERVE;
        assertTrue(StreamMp4Policy.hasRemuxSpace(need,size));
        assertFalse(StreamMp4Policy.hasRemuxSpace(need-1,size));
        assertFalse(StreamMp4Policy.hasRemuxSpace(-1,size));
        assertFalse(StreamMp4Policy.hasRemuxSpace(Long.MAX_VALUE,Long.MAX_VALUE));
        assertFalse(StreamMp4Policy.hasRemuxSpace(need,0));
    }
}
