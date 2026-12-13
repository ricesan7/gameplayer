package jp.sharesave.android;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Clear, same-origin MPEG-TS media HLS with explicit server consent. */
final class LiveHlsPlaylist {
    static final String PERMISSION_HEADER="X-ShareSave-Recording";
    static final class Snapshot {
        final long sequence;
        final int targetSeconds;
        final boolean ended;
        final List<URI> segments;
        Snapshot(long sequence,int targetSeconds,boolean ended,List<URI> segments){
            this.sequence=sequence;this.targetSeconds=targetSeconds;this.ended=ended;this.segments=segments;
        }
    }
    static URI validateManifestUrl(String value) throws IOException{
        URI uri;
        try{uri=URI.create(value==null?"":value);}catch(IllegalArgumentException e){throw new IOException("HTTPS HLS URLが必要です");}
        validateUri(uri);
        if(!uri.getPath().toLowerCase(Locale.ROOT).endsWith(".m3u8"))throw new IOException("m3u8 URLを指定してください");
        return uri;
    }
    private static void validateUri(URI u) throws IOException{
        if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||
            u.getRawUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||
            u.getPath()==null||u.getPath().isEmpty())
            throw new IOException("認証情報・クエリを含まないHTTPS URLのみ対応します");
    }
    static void requirePermission(String value) throws IOException{
        if(!"allowed".equalsIgnoreCase(value==null?"":value.trim()))
            throw new IOException("配信元が録画を明示的に許可していません");
    }
    static URI segment(URI base,String raw) throws IOException{
        URI u;
        try{u=base.resolve(raw);}catch(IllegalArgumentException e){throw new IOException("セグメントURLが不正です");}
        validateUri(u);
        int basePort=base.getPort()<0?443:base.getPort(),port=u.getPort()<0?443:u.getPort();
        if(!base.getHost().equalsIgnoreCase(u.getHost())||basePort!=port||
                !u.getPath().toLowerCase(Locale.ROOT).endsWith(".ts"))
            throw new IOException("同一配信元のTSセグメント以外は未対応です");
        return u;
    }
    static Snapshot parse(URI base,String body) throws IOException{
        String[] lines=body.split("\\r?\\n");
        if(lines.length==0||!"#EXTM3U".equals(lines[0].trim()))throw new IOException("HLS形式ではありません");
        long seq=-1;int target=0;boolean ended=false,expect=false;
        ArrayList<URI> segments=new ArrayList<>();
        String sequence="#EXT-X-MEDIA-SEQUENCE:",duration="#EXT-X-TARGETDURATION:";
        try{
            for(String raw:lines){
                String line=raw.trim();
                if(line.isEmpty())continue;
                if(line.startsWith("#EXT-X-KEY:")&&!line.equals("#EXT-X-KEY:METHOD=NONE"))
                    throw new IOException("暗号化された配信は未対応です");
                for(String tag:new String[]{"#EXT-X-STREAM-INF","#EXT-X-I-FRAME-STREAM-INF","#EXT-X-MEDIA:","#EXT-X-MAP","#EXT-X-BYTERANGE","#EXT-X-DISCONTINUITY","#EXT-X-SKIP","#EXT-X-PART:","#EXT-X-PRELOAD-HINT","#EXT-X-GAP","#EXT-X-SESSION-KEY"})
                    if(line.startsWith(tag))throw new IOException("このHLS配信形式は未対応です");
                if(line.startsWith(sequence))seq=Long.parseLong(line.substring(sequence.length()).trim());
                else if(line.startsWith(duration))target=Integer.parseInt(line.substring(duration.length()).trim());
                else if(line.equals("#EXT-X-ENDLIST"))ended=true;
                else if(line.startsWith("#EXTINF:"))expect=true;
                else if(!line.startsWith("#")){
                    if(!expect||segments.size()>=2000)throw new IOException("プレイリストの構成が不正です");
                    segments.add(segment(base,line));expect=false;
                }
            }
        }catch(NumberFormatException e){throw new IOException("HLS番号が不正です");}
        if(seq<0||target<1||target>120||expect||segments.isEmpty()||seq>Long.MAX_VALUE-segments.size())
            throw new IOException("有効なライブメディアプレイリストではありません");
        return new Snapshot(seq,target,ended,segments);
    }
    static long initialSequence(Snapshot p) throws IOException{
        if(p.ended)throw new IOException("ライブ配信は終了済みです");
        return p.sequence+p.segments.size()-1;
    }
    static int nextIndex(Snapshot p,long next) throws IOException{
        if(next<p.sequence)throw new IOException("通信中断で配信データに欠落が生じました");
        long offset=next-p.sequence;
        return offset>=p.segments.size()?-1:(int)offset;
    }
}
