package jp.sharesave.android;

/** A conservative local-file remux policy. Source is retained until publication. */
final class StreamMp4Policy {
    private StreamMp4Policy(){}
    static boolean video(String mime){return "video/avc".equals(mime);}
    static boolean audio(String mime){return "audio/mp4a-latm".equals(mime);}
    static boolean hasRemuxSpace(long free,long source){
        if(source<=0||free<0||source>(Long.MAX_VALUE-DownloadSafety.RESERVE)/2)return false;
        return free>=2*source+DownloadSafety.RESERVE;
    }
}
