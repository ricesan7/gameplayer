package jp.sharesave.android;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local-only AVC/AAC MPEG-TS remux, no screen recording, decoding or networking. */
final class LocalTsMp4 {
    interface Progress {void update(long bytes);}
    private LocalTsMp4(){}
    private static void checkCancel(AtomicBoolean cancel) throws IOException{
        if(cancel.get()||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("MP4格納を中断しました");
    }
    static void remux(File source,File target,AtomicBoolean cancel,Progress progress) throws Exception{
        MediaExtractor input=new MediaExtractor();
        MediaMuxer mux=null;
        boolean started=false,success=false;
        int videoCount=0,audioCount=0;
        try{
            checkCancel(cancel);
            if(!source.isFile()||source.length()<=0||source.equals(target))
                throw new IOException("変換元ファイルがありません");
            input.setDataSource(source.getAbsolutePath());
            int n=input.getTrackCount();
            int[] tracks=new int[n],counts=new int[n];
            long[] previous=new long[n];
            Arrays.fill(tracks,-1);
            Arrays.fill(previous,-1L);
            mux=new MediaMuxer(target.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for(int i=0;i<n;i++){
                MediaFormat format=input.getTrackFormat(i);
                String type=format.getString(MediaFormat.KEY_MIME);
                if(StreamMp4Policy.video(type))videoCount++;
                else if(StreamMp4Policy.audio(type))audioCount++;
                else if(type!=null&&(type.startsWith("video/")||type.startsWith("audio/")))
                    throw new IOException("MP4格納に未対応のコーデックです");
                else continue;
                if(!format.containsKey("csd-0")||StreamMp4Policy.video(type)&&!format.containsKey("csd-1"))
                    throw new IOException("コーデック初期化情報がありません");
                tracks[i]=mux.addTrack(format);
                input.selectTrack(i);
            }
            if(videoCount!=1||audioCount>1)throw new IOException("映像・音声トラック構成が未対応です");
            mux.start();started=true;
            ByteBuffer buffer=ByteBuffer.allocateDirect(1024*1024);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long base=input.getSampleTime(),lastUpdate=0;
            if(base<0)throw new IOException("変換元にサンプルがありません");
            while(true){
                checkCancel(cancel);
                int track=input.getSampleTrackIndex();
                if(track<0)break;
                if(track>=tracks.length||tracks[track]<0)throw new IOException("予期しないトラックです");
                long time=input.getSampleTime()-base;
                if(time<0||time<previous[track])throw new IOException("タイムスタンプの不連続があります");
                long sample=input.getSampleSize();
                if(sample<=0||sample>32L*1024*1024)throw new IOException("サンプルサイズが未対応です");
                if(sample>buffer.capacity())buffer=ByteBuffer.allocateDirect((int)sample);
                int flags=input.getSampleFlags();
                if((flags&(MediaExtractor.SAMPLE_FLAG_ENCRYPTED|MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))!=0)
                    throw new IOException("暗号化または分割サンプルは未対応です");
                buffer.clear();
                int size=input.readSampleData(buffer,0);
                if(size!=sample)throw new IOException("サンプル取得サイズが一致しません");
                int muxFlags=(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0;
                if(counts[track]==0&&StreamMp4Policy.video(input.getTrackFormat(track).getString(MediaFormat.KEY_MIME))&&muxFlags==0)
                    throw new IOException("先頭映像がキーフレームではありません");
                buffer.position(0);buffer.limit(size);
                info.set(0,size,time,muxFlags);
                mux.writeSampleData(tracks[track],buffer,info);
                previous[track]=time;counts[track]++;
                long now=SystemClock.elapsedRealtime();
                if(now-lastUpdate>=1000){
                    if(!DownloadSafety.hasSpace(target.getParentFile().getUsableSpace(),0))
                        throw new IOException("MP4格納の空き容量が不足しています");
                    progress.update(target.length());lastUpdate=now;
                }
                if(!input.advance())break;
            }
            for(int i=0;i<n;i++)if(tracks[i]>=0&&counts[i]==0)
                throw new IOException("空の映像または音声トラックがあります");
            checkCancel(cancel);
            mux.stop();started=false;
            mux.release();mux=null;
            MediaExtractor verify=new MediaExtractor();
            try{
                verify.setDataSource(target.getAbsolutePath());
                if(verify.getTrackCount()!=videoCount+audioCount||target.length()<=0)
                    throw new IOException("MP4格納後のトラック検証に失敗しました");
                for(int i=0;i<verify.getTrackCount();i++){
                    verify.selectTrack(i);
                    if(verify.getSampleSize()<=0)throw new IOException("MP4のトラックが空です");
                    verify.unselectTrack(i);
                }
            }finally{verify.release();}
            checkCancel(cancel);
            success=true;
        }finally{
            if(mux!=null){
                if(started)try{mux.stop();}catch(Exception ignored){}
                try{mux.release();}catch(Exception ignored){}
            }
            input.release();
            if(!success)target.delete();
        }
    }
}
