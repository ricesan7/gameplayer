package jp.sharesave.android;

import android.app.Service;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.webkit.CookieManager;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.ffmpeg.FFmpeg;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DownloadService extends Service {
    public static final String ACTION_DOWNLOAD="jp.sharesave.android.DOWNLOAD";
    public static final String ACTION_RECORD_LIVE="jp.sharesave.android.RECORD_LIVE";
    public static final String ACTION_STOP_LIVE="jp.sharesave.android.STOP_LIVE";
    public static final String ACTION_SHARE="jp.sharesave.android.SHARE_MEDIA";
    public static final String ACTION_CANCEL="jp.sharesave.android.CANCEL";
    public static final String ACTION_UPDATE="jp.sharesave.android.UPDATE_ENGINE";
    public static final String ACTION_RECOVER="jp.sharesave.android.RECOVER_PENDING";
    public static final String ACTION_RESUME_QUEUE="jp.sharesave.android.RESUME_QUEUE";
    public static final String EXTRA_URL="url",EXTRA_REFERER="referer",EXTRA_UA="agent",
            EXTRA_ORIGIN="origin",EXTRA_MEDIA_COOKIE="mediaCookie",EXTRA_REFERER_COOKIE="refererCookie";
    public static final String EXTRA_URIS="uris";
    public static final String STATE_PREF="download_state";
    private static final String CHANNEL="sharesave_downloads";
    private static final int NOTIFICATION_ID=303;
    private volatile String engineAbortReason="";
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy=new AtomicBoolean(false);
    private final Object queueGate=new Object();
    // Cookies are held only in memory while jobs wait, never in the saved queue.
    private final Map<String,String[]> queuedAuth=new HashMap<>();
    private volatile boolean queueMode=false;
    private volatile String activeQueueId=null;
    private static volatile boolean running=false;
    public static boolean isRunning(){return running;}
    private final AtomicBoolean cancel=new AtomicBoolean(false);
    private final AtomicBoolean liveStop=new AtomicBoolean(false);
    private volatile boolean liveActive=false,liveFinalizing=false;
    private String liveResultMessage="ストリーミング保存が完了しました";
    public static void stopLiveFromActivity(Context c){
        if(isRunning())c.startService(new Intent(c,DownloadService.class).setAction(ACTION_STOP_LIVE));
    }
    private volatile String processId;
    private volatile boolean initialized;
    private volatile long expectedDirectBytes=-1;
    private volatile long expectedSavingBytes=-1;
    private volatile String processingStage="";
    private final ScheduledExecutorService watchdog=Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean timedOut=new AtomicBoolean(false);
    private volatile long lastEngineActivity=0;
    private volatile long lastOutputPersist=0;
    private volatile boolean monitorEngine=false;
    private volatile File monitoredOutputDir;
    private volatile long lastObservedBytes=0;
    private long outputBytes(File dir){
        if(dir==null||!dir.isDirectory())return 0;
        long total=0;
        File[] files=dir.listFiles();
        if(files!=null)for(File f:files)
            if(f.isFile()&&!f.getName().equals("browser-session-cookies.txt"))
                total+=Math.max(0,f.length());
        return total;
    }
    private volatile boolean timeoutWarningShown=false;
    private volatile String downloadStep="待機中";
    private void stage(String message){
        downloadStep=message;
        state(this).edit().putString("debug_stage",message).apply();
        publish(message,-1,true);
    }
    private void rememberOutput(String line){
        rememberLog(line);
        lastEngineActivity=android.os.SystemClock.elapsedRealtime();
        long now=lastEngineActivity;
        if(now-lastOutputPersist>1800){
            lastOutputPersist=now;
            state(this).edit()
                .putString("debug_last_line",DownloadErrorText.scrub(line))
                .apply();
        }
    }
    private void beginWatchdog(){
        timedOut.set(false);
        engineAbortReason="";
        timeoutWarningShown=false;
        lastObservedBytes=outputBytes(monitoredOutputDir);
        lastEngineActivity=android.os.SystemClock.elapsedRealtime();
        monitorEngine=true;
    }
    private void watchdogCheck(){
        if(!monitorEngine||!busy.get())return;
        long size=outputBytes(monitoredOutputDir);
        if(size!=lastObservedBytes){
            lastObservedBytes=size;
            lastEngineActivity=android.os.SystemClock.elapsedRealtime();
            timeoutWarningShown=false;
        }
        long idle=android.os.SystemClock.elapsedRealtime()-lastEngineActivity;
        boolean isMerging="MERGING".equals(processingStage);
        long warningAfter=DownloadSafety.warningMillis(isMerging);
        long abortAfter=DownloadSafety.abortMillis(isMerging);
        File work=monitoredOutputDir;
        long free=work==null?-1:work.getUsableSpace();
        state(this).edit().putLong("debug_work_bytes",size).putLong("debug_work_free",free).apply();
        if(work!=null&&!DownloadSafety.hasSpace(free,0)){
            abortEngine("作業領域の空き容量が不足したため中断しました。");
            return;
        }
        if(idle>=warningAfter && !timeoutWarningShown){
            timeoutWarningShown=true;
            state(this).edit().putString("debug_warning",
                isMerging?"動画結合の出力とファイル変化が180秒間ありません":
                    "取得エンジンの出力とファイル増加が90秒間止まっています").apply();
            publish("応答を待機中（通知から中止できます）",-1,true);
        }
        if(idle>=abortAfter)
            abortEngine("タイムアウト: "+(abortAfter/1000)+"秒間進捗がなかったため中断しました。");
    }
    private synchronized void abortEngine(String reason){
        if(!monitorEngine||timedOut.get())return;
        engineAbortReason=reason;
        timedOut.set(true);
        monitorEngine=false;
        state(this).edit().putString("debug_warning",reason).commit();
        String id=processId;
        if(id!=null)try{YoutubeDL.getInstance().destroyProcessById(id);}catch(Exception ignored){}
        publish(reason,-1,true);
    }
    private String abortReason(){
        return engineAbortReason.isEmpty()?"動画取得エンジンが応答しませんでした。":engineAbortReason;
    }
    private final ArrayDeque<String> engineLog=new ArrayDeque<>();
    private static final long UPDATE_INTERVAL=7L*24*60*60*1000;
    private void rememberLog(String line){
        if(line==null||line.isEmpty())return;
        synchronized(engineLog){
            if(engineLog.size()>=90)engineLog.removeFirst();
            engineLog.addLast(line.length()>1200?line.substring(0,1200):line);
        }
    }
    private ArrayList<String> getLogSnapshot(){
        synchronized(engineLog){return new ArrayList<>(engineLog);}
    }
    private void maybeUpdateEngine(boolean force) throws Exception{
        SharedPreferences p=state(this);
        long last=p.getLong("yt_dlp_update_checked",0);
        if(!force && System.currentTimeMillis()-last<UPDATE_INTERVAL)return;
        publish("yt-dlpの更新を確認しています…",-1,true);
        try{
            YoutubeDL.getInstance().updateYoutubeDL(
                getApplicationContext(),YoutubeDL.UpdateChannel._STABLE);
            p.edit().putLong("yt_dlp_update_checked",System.currentTimeMillis())
              .putString("engine_update_status","yt-dlpの更新を確認しました").apply();
            rememberLog("yt-dlp updater: stable update checked");
        }catch(Exception e){
            p.edit().putLong("yt_dlp_update_checked",System.currentTimeMillis())
              .putString("engine_update_status","更新確認に失敗: "+
                  DownloadErrorText.select(e.getMessage(),null)).apply();
            rememberLog("yt-dlp updater warning: "+e.getClass().getSimpleName());
            if(force)throw e;
        }
    }
    private volatile String lastNotification="";
    private volatile long lastNotifyMs=0;
    private PowerManager.WakeLock wakeLock;
    private NotificationManager manager;

    @Override public void onCreate(){
        super.onCreate();
        manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel channel=new NotificationChannel(CHANNEL,"ShareSave ダウンロード",NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("バックグラウンドのダウンロード状況");
        manager.createNotificationChannel(channel);
        watchdog.scheduleAtFixedRate(this::watchdogCheck,15,15,TimeUnit.SECONDS);
    }
    @Override public IBinder onBind(Intent i){return null;}
    public static SharedPreferences state(Context c){return c.getSharedPreferences(STATE_PREF,Context.MODE_PRIVATE);}
    public static void cancelFromActivity(Context c){
        Intent i=new Intent(c,DownloadService.class).setAction(ACTION_CANCEL);
        c.startService(i);
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String action=intent==null?null:intent.getAction();
        if(ACTION_STOP_LIVE.equals(action)){
            if(liveActive&&!liveFinalizing){
                liveStop.set(true);
                publish("ストリーミング取得を終了しています…",-1,true);
            }
            if(!busy.get())stopSelf();
            return START_NOT_STICKY;
        }
        if(ACTION_CANCEL.equals(action)){
            if(liveActive&&!liveFinalizing){
                liveStop.set(true);
                publish("ストリーミング取得を終了しています…",-1,true);
                return START_NOT_STICKY;
            }
            if(busy.get()){
                cancel.set(true);
                String id=processId;
                if(id!=null)try{YoutubeDL.getInstance().destroyProcessById(id);}catch(Exception ignored){}
                publish("現在の動画を中止しています…（待機中の予約は維持）",-1,true);
            }else stopSelf();
            return START_NOT_STICKY;
        }
        boolean queueRequest=ACTION_DOWNLOAD.equals(action)||
            ACTION_RESUME_QUEUE.equals(action);
        if(!queueRequest&&!ACTION_SHARE.equals(action)&&
            !ACTION_UPDATE.equals(action)&&!ACTION_RECOVER.equals(action)&&!ACTION_RECORD_LIVE.equals(action)){
            stopSelf();return START_NOT_STICKY;
        }
        if(queueRequest){
            synchronized(queueGate){
                if(ACTION_DOWNLOAD.equals(action)){
                    try{
                        DownloadQueueStore.EnqueueResult added=DownloadQueueStore.enqueue(this,intent);
                        state(this).edit().putString("queue_notice",added.message).apply();
                        if(added.added){
                            queuedAuth.put(added.id,new String[]{
                                intent.getStringExtra(EXTRA_MEDIA_COOKIE),
                                intent.getStringExtra(EXTRA_REFERER_COOKIE)
                            });
                        }else if(!DownloadQueueStore.hasPending(this)){
                            return START_NOT_STICKY;
                        }
                    }catch(Exception e){
                        state(this).edit().putString("queue_notice",
                            "予約に追加できません: "+DownloadErrorText.scrub(e.getMessage())).apply();
                        return START_NOT_STICKY;
                    }
                }
                if(busy.get())return START_NOT_STICKY;
                if(!DownloadQueueStore.hasPending(this)){
                    state(this).edit().putString("queue_notice","待機中の予約はありません").apply();
                    stopSelf();return START_NOT_STICKY;
                }
                busy.set(true);
            }
        }else if(!busy.compareAndSet(false,true)){
            state(this).edit().putString("queue_notice","動画保存中はこの操作を開始できません").apply();
            return START_NOT_STICKY;
        }
        cancel.set(false);
        liveStop.set(false);
        liveActive=ACTION_RECORD_LIVE.equals(action);
        liveFinalizing=false;
        liveResultMessage="ストリーミング保存が完了しました";
        processingStage="";
        monitorEngine=false;
        timedOut.set(false);
        synchronized(engineLog){engineLog.clear();}
        state(this).edit().remove("error_detail").remove("error_summary")
            .remove("error_type").remove("recovery_hint")
            .remove("debug_last_line").remove("debug_warning").remove("preflight_result")
            .putLong("debug_started_at",System.currentTimeMillis())
            .putLong("debug_work_bytes",0).putLong("debug_work_free",-1).putLong("debug_saved_bytes",0)
            .putString("debug_stage","ダウンロード準備中").apply();
        running=true;
        String label=queueRequest?"予約キューを開始しています…":"ダウンロード準備中";
        publish(label,-1,true);
        try{
            if(Build.VERSION.SDK_INT>=29)
                startForeground(NOTIFICATION_ID,notification(label,-1,true),
                   ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTIFICATION_ID,notification(label,-1,true));
        }catch(Exception e){
            busy.set(false);
            running=false;
            liveActive=false;
            state(this).edit().putBoolean("active",false).putString("message",
                "バックグラウンドサービスを開始できません: "+
                DownloadErrorText.scrub(e.getMessage())).apply();
            // Leave the queued jobs untouched for manual restart.
            stopSelf();
            return START_NOT_STICKY;
        }
        final Intent request=new Intent(intent);
        if(queueRequest)executor.submit(this::drainQueue);
        else executor.submit(()->executeRequest(request));
        return START_NOT_STICKY;
    }
    private String freshCookie(String url){
        if(url==null||url.isEmpty())return null;
        try{return CookieManager.getInstance().getCookie(url);}
        catch(Exception ignored){return null;}
    }
    /** Process strictly FIFO; failed or cancelled jobs never block later jobs. */
    private void drainQueue(){
        queueMode=true;
        try{
            for(;;){
                DownloadQueueStore.Item next;
                String[] remembered;
                synchronized(queueGate){
                    next=DownloadQueueStore.takeNext(this);
                    if(next==null){
                        // Enqueue and the transition to idle share queueGate, so
                        // newly added jobs cannot be stranded at the boundary.
                        break;
                    }
                    remembered=queuedAuth.remove(next.id);
                }
                activeQueueId=next.id;
                cancel.set(false);
                timedOut.set(false);
                monitorEngine=false;
                processingStage="";
                synchronized(engineLog){engineLog.clear();}
                state(this).edit().remove("error_detail").remove("error_summary")
                    .remove("error_type").remove("recovery_hint")
                    .remove("debug_last_line").remove("debug_warning").remove("preflight_result")
                    .putLong("debug_started_at",System.currentTimeMillis())
            .putLong("debug_work_bytes",0).putLong("debug_work_free",-1).putLong("debug_saved_bytes",0)
                    .putString("debug_stage","予約した動画を準備中").apply();
                Intent job=new Intent(this,DownloadService.class)
                    .setAction(ACTION_DOWNLOAD)
                    .putExtra(EXTRA_URL,next.url)
                    .putExtra(EXTRA_REFERER,next.referer.isEmpty()?null:next.referer)
                    .putExtra(EXTRA_ORIGIN,next.origin.isEmpty()?null:next.origin)
                    .putExtra(EXTRA_UA,next.agent.isEmpty()?null:next.agent);
                String mediaCookie=remembered!=null?remembered[0]:null;
                String refCookie=remembered!=null?remembered[1]:null;
                if(mediaCookie==null)mediaCookie=freshCookie(next.url);
                if(refCookie==null)refCookie=freshCookie(next.referer);
                job.putExtra(EXTRA_MEDIA_COOKIE,mediaCookie);
                job.putExtra(EXTRA_REFERER_COOKIE,refCookie);
                publish("予約した動画を開始: "+next.label,-1,true);
                boolean succeeded=executeRequest(job);
                String outcome=cancel.get()?DownloadQueueStore.CANCELLED:
                    succeeded?DownloadQueueStore.DONE:DownloadQueueStore.FAILED;
                String detail=succeeded?"保存完了":cancel.get()?"ユーザーが中止":
                    state(this).getString("error_summary","取得に失敗");
                DownloadQueueStore.finish(this,next.id,outcome,detail);
                activeQueueId=null;
                cancel.set(false);
                if(DownloadQueueStore.hasPending(this))
                    publish("次の予約を開始しています…",-1,true);
            }
        }catch(Exception e){
            state(this).edit().putString("queue_notice",
                "予約キューの処理を中断しました: "+
                DownloadErrorText.scrub(e.getMessage())).apply();
            String id=activeQueueId;
            if(id!=null)try{
                DownloadQueueStore.finish(this,id,DownloadQueueStore.INTERRUPTED,
                    "キュー処理が中断されました。再予約してください。");
            }catch(Exception ignored){}
        }finally{
            queueMode=false;
            activeQueueId=null;
            synchronized(queueGate){
                // An enqueue might have arrived between the final takeNext
                // and this block; keep the foreground session alive in that
                // case rather than briefly stopping/restarting the service.
                try{
                    if(DownloadQueueStore.hasPending(this)){
                        executor.submit(this::drainQueue);
                        return;
                    }
                }catch(Exception e){
                    state(this).edit().putString("queue_notice",
                        "予約一覧を読み込めません。DL管理で確認してください。").apply();
                }
                busy.set(false);
                running=false;
                state(this).edit().putBoolean("active",false).apply();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }
    }
    private Notification notification(String description,int percent,boolean active){
        Intent home=new Intent(this,MainActivity.class);
        home.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent open=PendingIntent.getActivity(this,11,home,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(active?"ShareSave 動画を保存中":"ShareSave")
            .setContentText(description)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(active)
            .setAutoCancel(!active)
            .setVisibility(Notification.VISIBILITY_PRIVATE);
        if(active){
            b.setProgress(100,Math.max(0,percent),percent<0);
            Intent stop=new Intent(this,DownloadService.class).setAction(liveActive&&!liveFinalizing?ACTION_STOP_LIVE:ACTION_CANCEL);
            PendingIntent pi=PendingIntent.getService(this,12,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            b.addAction(android.R.drawable.ic_menu_close_clear_cancel,liveActive&&!liveFinalizing?"取得停止・保存":"中止",pi);
        }
        return b.build();
    }
    private void publish(String message,int percent,boolean active){
        long now=android.os.SystemClock.elapsedRealtime();
        // Avoid a SharedPreferences write for every FFmpeg line or HLS fragment.
        // Show phase changes immediately, but throttle numeric percentages.
        if(active&&percent>=0&&now-lastNotifyMs<700)return;
        if(active&&percent<0&&message.equals(lastNotification)&&now-lastNotifyMs<900)return;
        state(this).edit().putString("message",message).putInt("percent",percent)
            .putBoolean("active",active).apply();
        lastNotification=message;
        lastNotifyMs=now;
        if(manager!=null)manager.notify(NOTIFICATION_ID,notification(message,percent,active));
    }
    private boolean executeRequest(Intent request){
        boolean succeeded=false;
        try{
            DownloadDiagnostics.begin(this);
            stage("バックグラウンド処理を開始しました");
            PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
            wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"ShareSave:Downloading");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(6*60*60*1000L);
            if(ACTION_UPDATE.equals(request.getAction())){
                if(!initialized){
                    YoutubeDL.getInstance().init(getApplicationContext());
                    initialized=true;
                }
                maybeUpdateEngine(true);
            }else if(ACTION_RECOVER.equals(request.getAction())){
                restorePendingVideo();
            }else if(ACTION_RECORD_LIVE.equals(request.getAction())){
                recordAuthorizedLive(request.getStringExtra(EXTRA_URL));
            }else if(ACTION_SHARE.equals(request.getAction()))saveStreams(request);
            else{
                String url=request.getStringExtra(EXTRA_URL);
                if(!StreamDetails.safe(url))throw new IOException("HTTPS動画URLが必要です");
                stage("動画の取得方法を確認しています");
                String referer=request.getStringExtra(EXTRA_REFERER);
                if(directMedia(url) && referer==null) downloadDirect(url,cancel);
                else downloadPost(url,cancel,referer,request.getStringExtra(EXTRA_UA),
                        request.getStringExtra(EXTRA_ORIGIN),request.getStringExtra(EXTRA_MEDIA_COOKIE),
                        request.getStringExtra(EXTRA_REFERER_COOKIE));
            }
            if(timedOut.get())throw new IOException(abortReason());
            if(cancel.get())throw new InterruptedIOException("ユーザーが中止しました");
            finish(ACTION_UPDATE.equals(request.getAction())?
                "yt-dlpの更新確認が完了しました":
                ACTION_RECOVER.equals(request.getAction())?
                "保留していた動画の保存が完了しました":ACTION_RECORD_LIVE.equals(request.getAction())?
                liveResultMessage:"ダウンロードが完了しました",false,true);
            succeeded=true;
            DownloadDiagnostics.complete(this);
        }catch(Exception e){
            if(timedOut.get())e=new IOException(abortReason(),e);
            ArrayList<String> logged=getLogSnapshot();
            String summary=DownloadErrorText.select(e.getMessage(),logged);
            String detail=DownloadErrorText.details(e.getMessage(),logged);
            DownloadFailureClassifier.Result classified=
                DownloadFailureClassifier.evaluate(e.getMessage(),logged);
            state(this).edit()
                .putString("error_summary",summary)
                .putString("error_detail",detail)
                .putString("error_type",classified.category)
                .putString("recovery_hint",classified.guidance)
                .apply();
            DownloadDiagnostics.failure(this,classified.category,e.getMessage(),summary);
            finish(cancel.get()?"ダウンロードを中止しました":
                "保存失敗: "+classified.category+"。"+classified.guidance,cancel.get(),false);
        }finally{
            processingStage="";
            monitorEngine=false;
            monitoredOutputDir=null;
            String id=processId;processId=null;
            if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();
            liveActive=false;
            liveFinalizing=false;
            if(!queueMode){
                busy.set(false);
                running=false;
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            }
        }
        return succeeded;
    }
     private void finish(String message,boolean cancelled,boolean succeeded){
        publish(message,succeeded?100:-1,false);
        Notification.Builder n=new Notification.Builder(this,CHANNEL)
            .setSmallIcon(succeeded?android.R.drawable.stat_sys_download_done:
                android.R.drawable.stat_notify_error)
            .setContentTitle("ShareSave").setContentText(message)
            .setAutoCancel(true);
        PendingIntent open=PendingIntent.getActivity(this,13,
            new Intent(this,SavedVideosActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        n.setContentIntent(open);
        manager.notify(NOTIFICATION_ID+1,n.build());
    }
    @Override public void onTimeout(int startId,int fgsType){
        DownloadDiagnostics.failure(this,"Android実行時間制限","Androidのバックグラウンド実行時間制限に達しました","");
        cancel.set(true);
        String id=processId;
        if(id!=null)try{YoutubeDL.getInstance().destroyProcessById(id);}catch(Exception ignored){}
        state(this).edit().putBoolean("active",false).putString("message","Androidのバックグラウンド実行時間制限に達しました").apply();
        stopSelf();
    }
    @Override public void onDestroy(){
        running=false;
        // Prevent stale UI state if Android stops the service.
        state(this).edit().putBoolean("active",false).apply();
        cancel.set(true);
        String id=processId;
        if(id!=null)try{YoutubeDL.getInstance().destroyProcessById(id);}catch(Exception ignored){}
        if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();
        executor.shutdownNow();
        watchdog.shutdownNow();
        super.onDestroy();
    }
    private void recordAuthorizedLive(String url) throws Exception{
        stage("配信元の保存許可とHLS形式を確認しています…");
        File dir=PendingVideoStore.directory(this);
        if(!dir.exists()&&!dir.mkdirs())throw new IOException("保留フォルダを作成できません");
        String base="live_"+System.currentTimeMillis()+"_"+UUID.randomUUID();
        File output=new File(dir,base+".ts");
        File mp4=new File(dir,base+".mp4.tmp");
        try{
            // Existing server opt-in and clear HLS checks are unchanged.
            AuthorizedLiveRecorder.record(url,output,liveStop,cancel,(elapsed,bytes)->{
                state(this).edit().putLong("debug_work_bytes",bytes)
                    .putLong("debug_work_free",dir.getUsableSpace()).apply();
                stage("ストリーミング取得中 "+(elapsed/60)+"分"+(elapsed%60)+"秒 / "+StreamDetails.formatBytes(bytes));
            });
            if(cancel.get())throw new InterruptedIOException("取得が中断されました");
            if(output.length()==0)throw new IOException("保存できる配信データはありません");
            liveFinalizing=true;
            File selected=output;
            String mime="video/mp2t",name=base+".ts";
            if(StreamMp4Policy.hasRemuxSpace(dir.getUsableSpace(),output.length())){
                try{
                    stage("MP4形式へ無劣化で格納しています…");
                    LocalTsMp4.remux(output,mp4,cancel,bytes->{
                        state(this).edit().putLong("debug_work_bytes",output.length()+bytes)
                            .putLong("debug_work_free",dir.getUsableSpace()).apply();
                        publish("MP4格納中 "+StreamDetails.formatBytes(bytes),-1,true);
                    });
                    selected=mp4;mime="video/mp4";name=base+".mp4";
                }catch(Exception e){
                    mp4.delete();
                    if(cancel.get()||Thread.currentThread().isInterrupted())throw e;
                    rememberLog("MP4格納を省略: "+DownloadErrorText.scrub(e.getMessage()));
                }
            }
            if(cancel.get())throw new InterruptedIOException("保存が中断されました");
            expectedSavingBytes=selected.length();
            stage("配信ファイルを端末へ保存しています…");
            try(InputStream in=new FileInputStream(selected)){
                store(in,mime,name,cancel);
            }finally{expectedSavingBytes=-1;}
            liveResultMessage=selected==mp4?"ストリーミング保存完了（MP4）":
                "ストリーミング保存完了（元のTS形式）";
            if(!output.delete())rememberLog("取得済み原本の削除に失敗しました");
        }catch(Exception e){
            if(output.length()>0)throw new IOException("保存中断。取得済みTSを保留しました。設定から復旧できます。 "+
                DownloadErrorText.scrub(e.getMessage()),e);
            throw e;
        }finally{
            if(mp4.exists())mp4.delete();
            if(output.exists()&&output.length()==0)output.delete();
        }
    }
    private boolean directMedia(String url){
        try{
            String path=new URI(url).getPath().toLowerCase(Locale.ROOT);
            return path.endsWith(".mp4")||path.endsWith(".webm")||path.endsWith(".m4v")||
                   path.endsWith(".mov")||path.endsWith(".jpg")||path.endsWith(".jpeg")||
                   path.endsWith(".png")||path.endsWith(".webp");
        }catch(Exception ignored){return false;}
    }
    private void saveStreams(Intent intent) throws Exception{
        ArrayList<Uri> uris=intent.getParcelableArrayListExtra(EXTRA_URIS);
        if(uris==null||uris.isEmpty())throw new IOException("共有ファイルがありません");
        int saved=0;
        for(Uri uri:uris){
            if(cancel.get())throw new InterruptedIOException("中止しました");
            String mime=getContentResolver().getType(uri);
            if(mime==null||(!mime.startsWith("video/")&&!mime.startsWith("image/")))
                throw new IOException("動画または画像のみ保存できます");
            publish("共有ファイルを保存中 "+(saved+1)+"/"+uris.size(),-1,true);
            try(InputStream in=getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException("ファイルが読めません");
                store(in,mime,"shared_"+System.currentTimeMillis()+"_"+saved,cancel);
            }
            saved++;
        }
    }
    private void downloadDirect(String link,AtomicBoolean stopFlag) throws Exception {
        URL url=new URL(link);
        for(int i=0;i<5;i++) {
            if(!StreamDetails.safe(url.toString()))throw new IOException("安全なURLではありません。");
            HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);c.setReadTimeout(60000);
            c.setRequestProperty("Accept-Encoding","identity");
            c.setRequestProperty("User-Agent","ShareSave/0.8.0");
            try {
                int code=c.getResponseCode();
                if(code>=300&&code<400) {
                    String location=c.getHeaderField("Location");
                    if(location==null)throw new IOException("転送先が不明です。");
                    url=new URL(url,location);
                    continue;
                }
                if(code!=200)throw new IOException("HTTP "+code);
                String type=c.getContentType();
                if(type!=null)type=type.split(";")[0].trim().toLowerCase(Locale.ROOT);
                if(type==null||(!type.startsWith("video/")&&!type.startsWith("image/")))
                    throw new IOException("URLは動画/画像データを返しません。");
                long size=c.getContentLengthLong();
                if(size>0)requireMediaSpace(size);
                expectedDirectBytes=size;
                try(InputStream in=c.getInputStream()){
                    store(in,type,"video_"+System.currentTimeMillis(),stopFlag);
                }finally{expectedDirectBytes=-1;}
                return;
            }finally{c.disconnect();}
        }
        throw new IOException("転送が多すぎます。");
    }
    private void downloadPost(String link,AtomicBoolean stopFlag,String referer,String userAgent,
                              String origin,String mediaCookies,String refererCookies) throws Exception {
        boolean fastHls=StreamPreflight.isManifest(link) &&
            state(this).getBoolean("hls_fast_save",true);
        state(this).edit().putString("hls_save_mode",fastHls?
            "互換HLS取得・MP4修復処理だけ省略":"従来のMP4取得").apply();
        if(StreamPreflight.isManifest(link)){
            stage("HLS/DASH配信先のHTTP接続を確認しています…");
            try{
                StreamPreflight.Result check=StreamPreflight.check(
                    link,referer,userAgent,origin,mediaCookies);
                state(this).edit().putString("preflight_result",check.message).apply();
                rememberLog("Preflight: "+check.message);
            }catch(IOException probeError){
                String safe=DownloadErrorText.scrub(probeError.getMessage());
                state(this).edit().putString("preflight_result","接続失敗: "+safe).apply();
                throw new IOException("配信URLへの接続確認に失敗: "+safe,probeError);
            }
        }else state(this).edit().putString("preflight_result","動画ページURL（HLS事前検査対象外）").apply();
        if(!initialized){
            synchronized(this){
                if(!initialized){
                    stage("動画取得エンジンを初期化中…");
                    YoutubeDL.getInstance().init(getApplicationContext());
                    FFmpeg.getInstance().init(getApplicationContext());
                    initialized=true;
                }
            }
        }
        // Install the official, checksum-pinned 2026.08.19 yt-dlp from APK assets.
        // It contains upstream fix #15049 for the 2025.11.12 closed-file bug.
        stage("修正版yt-dlpを確認しています…");
        String effectiveVersion=BundledYtDlp.ensure(getApplicationContext());
        state(this).edit().putString("engine_core_version",effectiveVersion).apply();
        rememberLog("ShareSave yt-dlp core: "+effectiveVersion);
        stage("動画の配信URLを解析しています…");
        File temp=new File(getCacheDir(),"extract-"+UUID.randomUUID());
        if(!DownloadSafety.hasSpace(getCacheDir().getUsableSpace(),0))
            throw new IOException("作業領域の空き容量が不足しています。");
        if(!temp.mkdirs())throw new IOException("作業領域を作成できません。");
        monitoredOutputDir=temp;
        processId="sharesave-"+UUID.randomUUID();
        try {
            File jar=new File(temp,"browser-session-cookies.txt");
            int cookieCount=SessionCookies.writeCookieJar(
                jar,link,mediaCookies,referer,refererCookies);
            YoutubeDLRequest req=new YoutubeDLRequest(link);
            if(cookieCount>0)req.addOption("--cookies",jar.getAbsolutePath());
            req.addOption("--ignore-config");
            req.addOption("--no-playlist");
            req.addOption("--no-write-thumbnail");
            req.addOption("--no-write-info-json");
            req.addOption("--socket-timeout",60);
            // Compressed manifests triggered yt-dlp's 2025.11.12 urllib bug.
            // Request uncompressed HTTP bodies even when a different core is installed.
            req.addOption("--add-header","Accept-Encoding: identity");
            req.addOption("--fragment-retries",5);
            req.addOption("--abort-on-unavailable-fragments");
            req.addOption("--retry-sleep","fragment:exp=1:20");
            req.addOption("--retry-sleep","http:exp=1:20");
            req.addOption("--extractor-retries",2);
            req.addOption("--newline");
            // HLS and DASH are fragmented streams, not browser-cache files.
            // Be conservative: many parallel fragments can trigger CDN rate limits.
            req.addOption("--concurrent-fragments",1);
            if(referer!=null)req.addOption("--referer",referer);
            if(origin!=null)req.addOption("--add-header","Origin:"+origin);
            if(userAgent!=null&&!userAgent.isEmpty())req.addOption("--user-agent",userAgent);
            req.addOption("--retries",5);
            req.addOption("--continue");
            // Prefer a complete audio+video format: it avoids lengthy FFmpeg
            // merging when an already muxed HLS format is available.
            // Split best-video/best-audio remains the fallback.
            req.addOption("-f","b/bv*+ba");
            // Keep the downloader/protocol selection from v1.1.0 that
            // successfully transferred all 1175 HLS fragments. The
            // --hls-use-mpegts override added in v1.2.0 changes the native
            // HLS downloader's behavior and can stall on some providers.
            // Skipping *only* FFmpeg FixupM3u8 avoids the prior 2.36GiB remux.
            if(fastHls){
                req.addOption("--fixup","never");
            }
            req.addOption("--merge-output-format","mp4");
            rememberLog(fastHls?
                "HLS compatibility transport + no FixupM3u8":
                "HLS original v1.1 transport + standard FFmpeg fixup");
            state(this).edit().putString("download_strategy",
                fastHls?"v1.1-compatible-no-fixup":"v1.1-original-mp4").apply();
            req.addOption("--restrict-filenames");
            req.addOption("-o",new File(temp,"%(id)s.%(ext)s").getAbsolutePath());
            processingStage="DOWNLOADING";
            beginWatchdog();
            stage("動画を解析・取得しています…");
            DownloadProgress tracker=new DownloadProgress();
            final AtomicBoolean merging=new AtomicBoolean(false);
            try{
                // Capture both stdout and stderr: FFmpeg progress in the wrapper
                // is reported as a synthetic 99%, not video completion.
                YoutubeDL.getInstance().execute(req,processId,true,(percent,eta,line)->{
                    rememberOutput(line);
                    if(!stopFlag.get()&&!timedOut.get()){
                        DownloadProgress.State state=tracker.accept(percent,line);
                        if(state.postProcessing && merging.compareAndSet(false,true)){
                            processingStage="MERGING";
                            stage("動画と音声を結合・最終処理中（完了率は未取得）");
                        }else if(!merging.get()){
                            publish(state.stage,state.percent,true);
                        }else{
                            publish("動画と音声を結合・最終処理中（完了率は未取得）",-1,true);
                        }
                    }
                    return kotlin.Unit.INSTANCE;
                });
            }catch(Exception engineError){
                // If a complete HLS transfer already finished, never discard 2+ GiB
                // solely because FFmpeg's subsequent MP4 fix-up stalled/failed.
                // The raw transport stream is playable on compatible players.
                if(!fastHls && !stopFlag.get()){
                    ArrayList<String> output=getLogSnapshot();
                    boolean finished=false,fixup=false;
                    for(String line:output){
                        if(line.startsWith("[download]")&&line.contains("100%"))finished=true;
                        if(line.contains("[FixupM3u8]"))fixup=true;
                    }
                    if(finished && fixup){
                        monitorEngine=false;
                        File raw=HlsFileOutput.findOriginalTransport(temp);
                        if(raw!=null){
                            timedOut.set(false);
                            File saved=HlsFileOutput.correctExtension(raw);
                            
                            stage("MP4変換に失敗したため、取得済みTS動画を救出しています…");
                            publishCompletedVideo(saved,stopFlag);
                            state(this).edit().putString("hls_save_mode",
                                "MP4変換に失敗したためTS動画を救出").apply();
                            rememberLog("ShareSave: raw MPEG-TS salvaged after FFmpeg fixup failure");
                            return;
                        }
                    }
                }
                throw engineError;
            }finally{monitorEngine=false;processingStage="SAVING";}
            if(timedOut.get())throw new IOException(abortReason());
            if(stopFlag.get())throw new IOException("中止しました。");
            stage("ダウンロード完了・保存ファイルを検証中…");
            File[] files=temp.listFiles(f->f.isFile() &&
                !f.getName().equals("browser-session-cookies.txt"));
            if(files==null||files.length==0)
                throw new IOException("動画ファイルが生成されませんでした。");
            if(files.length>40)throw new IOException("生成されたファイルが多すぎます。");
            // The largest completed video is usually the merged output.
            // Do not publish .part/.ytdl, audio-only or intermediate fragments.
            File result=CompletedVideoFile.choose(files);
            if(result==null)
                throw new IOException("完成した動画ファイルが見つかりません。エラー詳細を確認してください。");
            if(fastHls){
                // yt-dlp can label transport stream bytes with a .mp4 suffix.
                // Never publish an MPEG-TS file as video/mp4.
                result=HlsFileOutput.correctExtension(result);
            }
            if(result.length()==0)
                throw new IOException("保存する動画のサイズが不正です。");
            String type=CompletedVideoFile.mime(result.getName());
            if(type==null)throw new IOException("未対応の動画形式です。");
            publishCompletedVideo(result,stopFlag);
        }finally {
            processId=null;
            monitoredOutputDir=null;
            File[] files=temp.listFiles();
            if(files!=null)for(File f:files)f.delete();
            temp.delete();
        }
    }
    private void publishCompletedVideo(File video,AtomicBoolean stopFlag) throws Exception{
        if(video==null||!video.isFile()||video.length()==0)throw new IOException("動画ファイルがありません");
        String type=CompletedVideoFile.mime(video.getName());
        if(type==null)throw new IOException("動画の保存形式を判定できません");
        long space=PendingVideoStore.freeSpaceForMedia(this);
        long needed=DownloadSafety.requiredSpace(video.length());
        if(!DownloadSafety.hasSpace(space,video.length())){
            File pending=PendingVideoStore.hold(this,video);
            throw new IOException("端末への保存容量が不足しています。"+
                "取得済み動画を保留しました。少なくとも"+
                (needed/(1024*1024))+"MB程度の空きを確保し、設定から復旧してください。");
        }
        expectedSavingBytes=video.length();
        try(InputStream in=new FileInputStream(video)){
            stage("動画ファイルを端末へ保存しています…");
            store(in,type,video.getName(),stopFlag);
        }catch(Exception e){
            // Preserve the successfully downloaded data for a future save attempt.
            if(!stopFlag.get()&&video.exists()){
                boolean held=false;
                try{
                    PendingVideoStore.hold(this,video);
                    held=true;
                }catch(IOException holdError){
                    e.addSuppressed(holdError);
                }
                if(held)throw new IOException(
                    "端末保存に失敗しましたが動画を保留しました。設定の「保留動画を復旧」から再試行できます。",e);
            }
            throw e;
        }finally{expectedSavingBytes=-1;}
    }
    private void restorePendingVideo() throws Exception{
        File file=PendingVideoStore.newest(this);
        if(file==null){
            stage("以前の変換処理で残った動画を探しています…");
            file=PendingVideoStore.adoptOrphanedHls(this);
        }
        if(file==null)throw new IOException(
            "保留された動画は見つかりませんでした。旧バージョンで一時ファイルが削除された可能性があります。");
        stage("保存待ちの動画を端末へ復旧しています…");
        requireMediaSpace(file.length());
        expectedSavingBytes=file.length();
        try(InputStream in=new FileInputStream(file)){
            store(in,CompletedVideoFile.mime(file.getName()),file.getName(),cancel);
        }finally{expectedSavingBytes=-1;}
        if(!file.delete())rememberLog("Pending video cleanup failed: "+file.getName());
    }
    private void requireMediaSpace(long remaining) throws IOException {
        if(!DownloadSafety.hasSpace(PendingVideoStore.freeSpaceForMedia(this),remaining))
            throw new IOException("端末への保存容量が不足しています。空き容量を確保してください。");
    }
    private void store(InputStream in,String type,String filename,AtomicBoolean stopFlag) throws Exception {
        long expected=expectedSavingBytes>0?expectedSavingBytes:expectedDirectBytes;
        requireMediaSpace(Math.max(0,expected));
        boolean image=type.startsWith("image/");
        String ext=image?(type.contains("png")?".png":type.contains("webp")?".webp":".jpg"):
            type.equals("video/mp2t")?".ts":type.equals("video/x-matroska")?".mkv":
            type.equals("video/quicktime")?".mov":type.contains("webm")?".webm":".mp4";
        String name=filename.matches(".*\\.[a-zA-Z0-9]{2,5}$")?filename:filename+ext;
        name=name.replaceAll("[^a-zA-Z0-9._-]","_");
        ContentValues values=new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        values.put(MediaStore.MediaColumns.MIME_TYPE,type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                (image?Environment.DIRECTORY_PICTURES:Environment.DIRECTORY_MOVIES)+"/ShareSave");
        values.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri collection=image?MediaStore.Images.Media.EXTERNAL_CONTENT_URI:MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        Uri uri=getContentResolver().insert(collection,values);
        if(uri==null)throw new IOException("保存先を作成できませんでした。");
        boolean okay=false;
        try(OutputStream out=getContentResolver().openOutputStream(uri)){
            if(out==null)throw new IOException("保存先を開けませんでした。");
            byte[] buf=new byte[65536];long total=0;long checked=0;int n;
            publish("端末へ保存しています…",-1,true);
            while((n=in.read(buf))!=-1){
                if(stopFlag.get())throw new IOException("中止しました。");
                total+=n;
                out.write(buf,0,n);
                if(total-checked>=16L*1024*1024){
                    checked=total;
                    state(this).edit().putLong("debug_saved_bytes",total).apply();
                    requireMediaSpace(0);
                }
                if(expected>0){
                    int copied=(int)Math.min(100,Math.round(total*100.0/expected));
                    // Reserve actual 100% for a fully closed, published MediaStore item.
                    int shown=90+(copied*9/100);
                    publish("端末へ保存中 "+copied+"%（最終工程）",shown,true);
                }
            }
            state(this).edit().putLong("debug_saved_bytes",total).apply();
            if(total==0)throw new IOException("動画が空でした。");
            if(expected>0 && total!=expected)throw new IOException("動画の取得サイズが一致しません。通信切断または保存不完全です。");
            // Wait for output.close() before marking the file visible to gallery.
        }catch(Exception writeError){
            try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}
            throw writeError;
        }
        try{
            stage("保存ファイルを確定しています…");
            ContentValues finish=new ContentValues();
            finish.put(MediaStore.MediaColumns.IS_PENDING,0);
            int updated=getContentResolver().update(uri,finish,null,null);
            if(updated!=1)throw new IOException("端末側が動画ファイルの公開に失敗しました。");
            okay=true;
        }finally{
            if(!okay)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}
        }
    }
}
