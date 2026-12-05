package jp.sharesave.android;
final class DownloadSafety {
    private DownloadSafety(){}
    static final long RESERVE=256L*1024*1024;
    static long requiredSpace(long bytes){
        long n=Math.max(0,bytes);
        return n>Long.MAX_VALUE-RESERVE?Long.MAX_VALUE:n+RESERVE;
    }
    static boolean hasSpace(long free,long bytes){
        return free<0||free>=requiredSpace(bytes);
    }
    static long warningMillis(boolean merging){return merging?180000L:90000L;}
    static long abortMillis(boolean merging){return merging?1200000L:600000L;}
}
