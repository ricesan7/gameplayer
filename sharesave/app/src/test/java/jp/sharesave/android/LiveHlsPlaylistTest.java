package jp.sharesave.android;
import org.junit.Test;
import java.io.IOException;
import java.net.URI;
import static org.junit.Assert.*;
public class LiveHlsPlaylistTest {
    private final URI base=URI.create("https://example.org/live/index.m3u8");
    private final String live="#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:12\n#EXTINF:6,\na.ts\n#EXTINF:6,\nb.ts\n";
    @Test public void sequenceAndPoll() throws Exception{
        LiveHlsPlaylist.Snapshot p=LiveHlsPlaylist.parse(base,live);
        assertEquals(13,LiveHlsPlaylist.initialSequence(p));
        assertEquals(1,LiveHlsPlaylist.nextIndex(p,13));
        assertEquals(-1,LiveHlsPlaylist.nextIndex(p,14));
        assertEquals("https://example.org/live/b.ts",p.segments.get(1).toString());
    }
    @Test public void permissionRequired() throws Exception{
        LiveHlsPlaylist.requirePermission("allowed");
        for(String denied:new String[]{null,"","denied","true"})
            try{LiveHlsPlaylist.requirePermission(denied);fail("missing opt-in");}catch(IOException expected){}
    }
    @Test public void unsupportedStreamsRejected() throws Exception{
        for(String tag:new String[]{"#EXT-X-KEY:METHOD=AES-128,URI=\"key\"","#EXT-X-MAP:URI=\"init.mp4\"","#EXT-X-STREAM-INF:BANDWIDTH=1234","#EXT-X-BYTERANGE:100","#EXT-X-DISCONTINUITY"}){
            try{LiveHlsPlaylist.parse(base,live+tag);fail(tag);}catch(IOException expected){}
        }
    }
    @Test public void rejectsExternalAndCredentialUrls() throws Exception{
        for(String url:new String[]{"https://other.example/a.ts","http://example.org/a.ts","https://example.org/a.ts?token=x","https://u:p@example.org/a.ts","https://example.org/a.mp4"}){
            try{LiveHlsPlaylist.segment(base,url);fail(url);}catch(IOException expected){}
        }
    }
    @Test public void missingSegmentStopsRatherThanSilentlySkipping() throws Exception{
        try{LiveHlsPlaylist.nextIndex(LiveHlsPlaylist.parse(base,live),11);fail();}catch(IOException expected){}
    }
    @Test public void vodRejected() throws Exception{
        try{LiveHlsPlaylist.initialSequence(LiveHlsPlaylist.parse(base,live+"#EXT-X-ENDLIST\n"));fail();}catch(IOException expected){}
    }
}
