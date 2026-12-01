package jp.sharesave.android;

import java.util.List;

/** Pure FIFO ordering rules, covered by fast JVM unit tests. */
final class DownloadQueueOrder {
    private DownloadQueueOrder(){}
    static boolean live(String status){
        return DownloadQueueStore.QUEUED.equals(status)||
            DownloadQueueStore.RUNNING.equals(status);
    }
    static int liveCount(List<String> statuses){
        int n=0;for(String status:statuses)if(live(status))n++;return n;
    }
    static int firstQueued(List<String> statuses){
        for(int i=0;i<statuses.size();i++)
            if(DownloadQueueStore.QUEUED.equals(statuses.get(i)))return i;
        return -1;
    }
    static int previousQueued(List<String> statuses,int position){
        if(position<0||position>=statuses.size()||
            !DownloadQueueStore.QUEUED.equals(statuses.get(position)))return -1;
        for(int i=position-1;i>=0;i--)
            if(DownloadQueueStore.QUEUED.equals(statuses.get(i)))return i;
        return -1;
    }
}
