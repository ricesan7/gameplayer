package jp.sharesave.android;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class DownloadQueueOrderTest {
    @Test public void onlyPendingJobsArePickedInOriginalOrder(){
        List<String> states=Arrays.asList(
            "done","running","queued","failed","queued","interrupted");
        assertEquals(2,DownloadQueueOrder.firstQueued(states));
        assertEquals(2,DownloadQueueOrder.previousQueued(states,4));
    }
    @Test public void promotionSkipsActiveAndCompletedJobs(){
        List<String> states=Arrays.asList(
            "running","queued","done","queued","cancelled","queued");
        assertEquals(-1,DownloadQueueOrder.previousQueued(states,1));
        assertEquals(1,DownloadQueueOrder.previousQueued(states,3));
        assertEquals(3,DownloadQueueOrder.previousQueued(states,5));
        assertEquals(-1,DownloadQueueOrder.previousQueued(states,4));
    }
    @Test public void countLiveSlotsAndEmptyQueue(){
        assertEquals(3,DownloadQueueOrder.liveCount(
            Arrays.asList("queued","done","running","queued","failed")));
        assertEquals(-1,DownloadQueueOrder.firstQueued(
            Arrays.asList("running","failed","done")));
        assertFalse(DownloadQueueOrder.live("interrupted"));
        assertTrue(DownloadQueueOrder.live("queued"));
    }
}
