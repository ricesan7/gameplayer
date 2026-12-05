package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class DownloadSafetyTest {
    @Test public void supportsLargeFiles(){
        for(long gib:new long[]{2,4,8,16}){
            long bytes=gib*1024*1024*1024L;
            assertTrue(DownloadSafety.hasSpace(bytes+DownloadSafety.RESERVE,bytes));
            assertFalse(DownloadSafety.hasSpace(bytes+DownloadSafety.RESERVE-1,bytes));
        }
    }
    @Test public void guardsStorageAndOverflow(){
        assertFalse(DownloadSafety.hasSpace(0,0));
        assertTrue(DownloadSafety.hasSpace(-1,0));
        assertEquals(Long.MAX_VALUE,DownloadSafety.requiredSpace(Long.MAX_VALUE));
    }
    @Test public void stageSpecificTimeouts(){
        assertTrue(DownloadSafety.abortMillis(true)>DownloadSafety.abortMillis(false));
        assertTrue(DownloadSafety.warningMillis(false)<DownloadSafety.abortMillis(false));
        assertTrue(DownloadSafety.warningMillis(true)<DownloadSafety.abortMillis(true));
    }
    @Test public void classifiesLargeFileFailures(){
        assertTrue(DownloadFailureClassifier.evaluate("ENOSPC",null).category.contains("容量不足"));
        assertTrue(DownloadFailureClassifier.evaluate("動画の取得サイズが一致しません",null).category.contains("途切れ"));
        assertTrue(DownloadFailureClassifier.evaluate("タイムアウト: 600秒",null).category.contains("タイムアウト"));
    }
}
