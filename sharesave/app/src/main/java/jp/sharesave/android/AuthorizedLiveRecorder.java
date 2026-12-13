package jp.sharesave.android;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/** Direct, explicitly permitted live HLS only. No browser credentials or redirects. */
final class AuthorizedLiveRecorder {
    interface Progress {void update(long seconds,long bytes);}
    private static final long MAX_SEGMENT=64L*1024*1024,MAX_DURATION=120L*60*1000;
    private static final class Rejected extends IOException {Rejected(String reason){super(reason);}}
    private AuthorizedLiveRecorder(){}
    private static boolean stopped(AtomicBoolean stop,AtomicBoolean cancel,long deadline){
        return stop.get()||cancel.get()||Thread.currentThread().isInterrupted()||SystemClock.elapsedRealtime()>=deadline;
    }
    private static HttpURLConnection connect(URI uri,boolean manifest) throws IOException{
        HttpURLConnection c=(HttpURLConnection)uri.toURL().openConnection();
        c.setConnectTimeout(8000);c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setRequestProperty("Accept-Encoding","identity");
        try{
            int status=c.getResponseCode();
            if(status!=200){
                if(status>=500)throw new IOException("HTTP "+status);
                throw new Rejected("配信元が取得を許可していません (HTTP "+status+")");
            }
            if(manifest){
                try{LiveHlsPlaylist.requirePermission(c.getHeaderField(LiveHlsPlaylist.PERMISSION_HEADER));}
                catch(IOException e){throw new Rejected(e.getMessage());}
            }
            return c;
        }catch(IOException e){c.disconnect();throw e;}
    }
    private static void pause(long ms,AtomicBoolean stop,AtomicBoolean cancel,long deadline) throws InterruptedException{
        long end=SystemClock.elapsedRealtime()+ms;
        while(!stopped(stop,cancel,deadline)&&SystemClock.elapsedRealtime()<end)
            Thread.sleep(Math.min(200,Math.max(1,end-SystemClock.elapsedRealtime())));
    }
    /** Copy only complete responses; a rejected response is never retried. */
    private static boolean fetch(URI uri,boolean manifest,File tmp,AtomicBoolean stop,AtomicBoolean cancel,long deadline) throws Exception{
        IOException last=null;
        long limit=manifest?1024*1024:MAX_SEGMENT;
        for(int attempt=0;attempt<3&&!stopped(stop,cancel,deadline);attempt++){
            HttpURLConnection c=null;
            try{
                c=connect(uri,manifest);
                long expected=c.getContentLengthLong(),count=0;
                if(expected>limit)throw new Rejected("取得容量上限を超えました");
                try(InputStream in=c.getInputStream();OutputStream out=new FileOutputStream(tmp)){
                    byte[] buf=new byte[65536];int n;
                    while((n=in.read(buf))!=-1){
                        if(stopped(stop,cancel,deadline))return false;
                        count+=n;
                        if(count>limit)throw new Rejected("取得容量上限を超えました");
                        if(!DownloadSafety.hasSpace(tmp.getParentFile().getUsableSpace(),n))
                            throw new Rejected("空き容量が不足しています");
                        out.write(buf,0,n);
                    }
                }
                if(expected>=0&&count!=expected)throw new IOException("取得サイズが一致しません");
                return true;
            }catch(Rejected e){throw e;}
            catch(IOException e){last=e;}
            finally{if(c!=null)c.disconnect();}
            pause(1000L*(attempt+1),stop,cancel,deadline);
        }
        if(stopped(stop,cancel,deadline))return false;
        throw last==null?new IOException("配信データを取得できません"):last;
    }
    private static void append(File output,File tmp) throws IOException{
        if(tmp.length()%188!=0||!HlsFileOutput.looksLikeMpegTs(tmp))throw new IOException("非暗号化MPEG-TSではありません");
        if(!DownloadSafety.hasSpace(output.getParentFile().getUsableSpace(),tmp.length()))
            throw new IOException("録画保存領域の空き容量が不足しています");
        try(RandomAccessFile out=new RandomAccessFile(output,"rw");InputStream in=new BufferedInputStream(new FileInputStream(tmp))){
            long before=out.length();out.seek(before);
            try{
                byte[] packet=new byte[188];
                while(true){
                    int n=in.read(packet);
                    if(n==-1)break;
                    while(n<188){
                        int got=in.read(packet,n,188-n);
                        if(got<0)throw new IOException("TSパケットが不完全です");
                        n+=got;
                    }
                    if((packet[0]&255)!=0x47||(packet[3]&0xC0)!=0)
                        throw new IOException("暗号化または不正なTSパケットです");
                    out.write(packet);
                }
                out.getFD().sync();
            }catch(IOException e){out.setLength(before);throw e;}
        }
    }
    static void record(String url,File output,AtomicBoolean stop,AtomicBoolean cancel,Progress progress) throws Exception{
        URI uri=LiveHlsPlaylist.validateManifestUrl(url);
        long started=SystemClock.elapsedRealtime(),deadline=started+MAX_DURATION,lastData=started,next=-1;
        File tmp=new File(output.getParentFile(),output.getName()+".segment.tmp");
        try{
            while(!stopped(stop,cancel,deadline)){
                if(!fetch(uri,true,tmp,stop,cancel,deadline))break;
                String body=new String(java.nio.file.Files.readAllBytes(tmp.toPath()),StandardCharsets.UTF_8);
                LiveHlsPlaylist.Snapshot p=LiveHlsPlaylist.parse(uri,body);
                if(next<0)next=LiveHlsPlaylist.initialSequence(p);
                int index;
                while(!stopped(stop,cancel,deadline)&&(index=LiveHlsPlaylist.nextIndex(p,next))>=0){
                    if(!fetch(p.segments.get(index),false,tmp,stop,cancel,deadline))break;
                    append(output,tmp);next++;
                    lastData=SystemClock.elapsedRealtime();
                    progress.update((lastData-started)/1000,output.length());
                }
                if(stopped(stop,cancel,deadline)||p.ended)break;
                long now=SystemClock.elapsedRealtime();
                if(now-lastData>120000L)throw new IOException("配信データの更新が停止しました");
                progress.update((now-started)/1000,output.length());
                pause(Math.max(500,Math.min(10000,p.targetSeconds*500L)),stop,cancel,deadline);
            }
        }finally{tmp.delete();}
    }
}
