package jp.sharesave.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.Parcelable;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceResponse;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.ffmpeg.FFmpeg;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;

public class MainActivity extends Activity {
    private static final int REQUEST_IMPORT_VIDEO=4107;
    private static final long LIMIT=4L*1024*1024*1024; // 4 GiB max for long HLS recordings
    private static final Pattern HTTPS=Pattern.compile("https://[^\\s<>\\\"']+",Pattern.CASE_INSENSITIVE);
    // Transfers are owned by DownloadService, not by the Activity lifecycle.
    private final Handler downloadUiHandler=new Handler(Looper.getMainLooper());
    private String lastTransferMessageShown="";
    private final Runnable updateDownloadUi=new Runnable(){
        @Override public void run(){
            SharedPreferences prefs=DownloadService.state(MainActivity.this);
            boolean active=DownloadService.isRunning();
            if(!active&&prefs.getBoolean("active",false))
                prefs.edit().putBoolean("active",false).apply();
            String message=prefs.getString("message","");
            int percent=prefs.getInt("percent",-1);
            if(active || (!message.isEmpty()&&!message.equals(lastTransferMessageShown))){
                lastTransferMessageShown=message;
                if(status!=null)status.setText(message);
                if(downloadPageStatus!=null)downloadPageStatus.setText(message);
                if(downloadPageProgress!=null){
                    downloadPageProgress.setVisibility(active?View.VISIBLE:View.GONE);
                    downloadPageProgress.setIndeterminate(percent<0);
                    if(percent>=0)downloadPageProgress.setProgress(percent);
                }
                if(progress!=null){
                    progress.setVisibility(active?View.VISIBLE:View.GONE);
                    progress.setIndeterminate(percent<0);
                    if(percent>=0)progress.setProgress(percent);
                }
                if(stop!=null)stop.setVisibility(active?View.VISIBLE:View.GONE);
            }
            refreshDownloadQueueUi();
            downloadUiHandler.postDelayed(this,850);
        }
    };
    private final ExecutorService previewPool=Executors.newFixedThreadPool(3);
    // Serialize opted-in frame previews; never launch 15 FFmpeg processes at once.
    private final ExecutorService framePreviewPool=Executors.newSingleThreadExecutor();
    private final LinkedHashMap<String,Bitmap> previewCache=new LinkedHashMap<>();
    private AtomicBoolean cancel=new AtomicBoolean(false);
    private volatile String processId;
    private EditText address;
    private TextView status;
    private ProgressBar progress;
    private WebView web;
    private Button stop;
    private int blue=ShareSaveTheme.BLUE;
    private LinearLayout homePage,browserPage,downloadsPage,settingsPage;
    private View homeContainer,browserContainer,downloadsContainer,settingsContainer;
    private TextView browserInfo,downloadPageStatus;
    private TextView downloadQueueCount,downloadQueueNotice;
    private LinearLayout downloadQueueItems;
    private Button resumeQueueButton;
    private String queueRenderSignature="";
    private ProgressBar downloadPageProgress;
    private Button navHome,navBrowser,navDownload,navLibrary,navSettings;
    private ShareSaveNavigationIcons navigationIcons;
    private final Set<WebView> popupViews=Collections.newSetFromMap(
        new IdentityHashMap<WebView,Boolean>());
    private int selectedTab=0;
    private void showTab(int tab){
        selectedTab=tab;
        if(homePage==null)return;
        homeContainer.setVisibility(tab==0?View.VISIBLE:View.GONE);
        browserContainer.setVisibility(tab==1?View.VISIBLE:View.GONE);
        downloadsContainer.setVisibility(tab==2?View.VISIBLE:View.GONE);
        settingsContainer.setVisibility(tab==3?View.VISIBLE:View.GONE);
        if(navigationIcons!=null){
            navigationIcons.apply(navHome,0,tab==0);
            navigationIcons.apply(navBrowser,1,tab==1);
            navigationIcons.apply(navDownload,2,tab==2);
            navigationIcons.apply(navLibrary,3,false);
            navigationIcons.apply(navSettings,4,tab==3);
        }
    }
    /** Queue cards show only sanitized host/filename, never signed URLs or cookies. */
    private void refreshDownloadQueueUi(){
        if(downloadQueueItems==null||downloadQueueCount==null)return;
        final List<DownloadQueueStore.Item> items;
        try{items=DownloadQueueStore.snapshot(this);}
        catch(Exception e){
            downloadQueueCount.setText("予約一覧を読み込めません");
            return;
        }
        int waiting=0,active=0;
        StringBuilder signature=new StringBuilder();
        for(DownloadQueueStore.Item item:items){
            if(item.pending())waiting++;
            if(item.active())active++;
            signature.append(item.id).append(':').append(item.status)
                .append(':').append(item.details).append(';');
        }
        boolean running=DownloadService.isRunning();
        String notice=DownloadService.state(this).getString("queue_notice","");
        signature.append('|').append(running).append('|').append(notice);
        downloadQueueCount.setText("実行中 "+active+"件  •  待機中 "+waiting+"件  /  上限 "+
            DownloadQueueStore.MAX_PENDING+"件");
        downloadQueueNotice.setText(notice.isEmpty()?
            "登録順に1件ずつ保存します。アプリが停止した場合、待機中の予約は再開できます。":
            notice);
        resumeQueueButton.setVisibility(!running&&waiting>0?View.VISIBLE:View.GONE);
        String key=signature.toString();
        if(queueRenderSignature.equals(key))return;
        queueRenderSignature=key;
        downloadQueueItems.removeAllViews();
        int index=0;
        for(DownloadQueueStore.Item item:items){
            // Recent completed/failed jobs remain visible in the same queue.
            LinearLayout card=ShareSaveTheme.card(this);
            LinearLayout.LayoutParams outer=ShareSaveTheme.bottomMargin(this,7);
            downloadQueueItems.addView(card,outer);
            String status=DownloadQueueStore.RUNNING.equals(item.status)?"取得中":
                DownloadQueueStore.QUEUED.equals(item.status)?"予約 "+(++index)+"番目":
                DownloadQueueStore.DONE.equals(item.status)?"保存完了":
                DownloadQueueStore.CANCELLED.equals(item.status)?"中止":
                DownloadQueueStore.INTERRUPTED.equals(item.status)?"処理中断":"保存失敗";
            TextView header=ShareSaveTheme.text(this,status+"  •  "+item.label,
                13,true,item.active()?ShareSaveTheme.CYAN:ShareSaveTheme.WHITE);
            header.setMaxLines(2);
            card.addView(header,lp(-1,-2));
            if(!item.details.isEmpty()){
                TextView detail=ShareSaveTheme.text(this,item.details,
                    11,false,ShareSaveTheme.SECONDARY);
                detail.setMaxLines(3);
                card.addView(detail,lp(-1,-2));
            }
            if(item.pending()){
                LinearLayout buttons=horizontal();
                Button up=ShareSaveTheme.button(this,"↑ 順番を上げる",false);
                Button remove=ShareSaveTheme.button(this,"✕ 予約を削除",false);
                addWeighted(buttons,up,40,5);
                addWeighted(buttons,remove,40,0);
                up.setOnClickListener(v->{
                    if(DownloadQueueStore.moveUp(this,item.id)){
                        queueRenderSignature="";
                        refreshDownloadQueueUi();
                    }
                });
                remove.setOnClickListener(v->{
                    if(DownloadQueueStore.removePending(this,item.id)){
                        queueRenderSignature="";
                        refreshDownloadQueueUi();
                    }
                });
                LinearLayout.LayoutParams actions=lp(-1,-2);
                actions.topMargin=dp(7);
                card.addView(buttons,actions);
            }
        }
        if(items.isEmpty()){
            TextView empty=ShareSaveTheme.text(this,"予約はありません。ブラウザの配信候補から動画を追加できます。",
                12,false,ShareSaveTheme.SECONDARY);
            downloadQueueItems.addView(empty,lp(-1,-2));
        }
    }
    private void resumeDownloadQueue(){
        try{
            startForegroundService(new Intent(this,DownloadService.class)
                .setAction(DownloadService.ACTION_RESUME_QUEUE));
            if(downloadPageStatus!=null)
                downloadPageStatus.setText("保存予約の再開を要求しました…");
        }catch(Exception e){
            display("予約キューを再開できません: "+
                DownloadErrorText.scrub(e.getMessage()));
        }
        queueRenderSignature="";
        refreshDownloadQueueUi();
    }
    private Button feature(String icon,String title,String details,Runnable action){
        Button b=ShareSaveTheme.button(this,icon+"  "+title+"\n"+details,false);
        b.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        b.setTextSize(12);
        b.setMinHeight(dp(76));
        b.setOnClickListener(v->action.run());
        return b;
    }
    private LinearLayout horizontal(){
        LinearLayout row=new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    private void addWeighted(LinearLayout parent,View v,int height,int rightMargin){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(height),1);
        p.rightMargin=dp(rightMargin);
        parent.addView(v,p);
    }
    private TextView section(String title){
        TextView tv=ShareSaveTheme.text(this,title,17,true,ShareSaveTheme.WHITE);
        tv.setPadding(0,dp(10),0,dp(9));
        return tv;
    }
    private void openLibrary(){
        startActivity(new Intent(this,SavedVideosActivity.class));
    }
    /** Confirm intentional cross-site navigation instead of silently losing image taps. */
    private void confirmUserNavigation(String target){
        if(!allowed(target)){
            display("安全でないリンク先をブロックしました。");
            return;
        }
        String current=web==null?null:web.getUrl();
        if(BrowserNavigationPolicy.sameHost(current,target)){
            openUrl(target);
            return;
        }
        String host=Uri.parse(target).getHost();
        if(isFinishing()||isDestroyed())return;
        new AlertDialog.Builder(this)
            .setTitle("別のサイトを開きますか？")
            .setMessage("移動先："+(host==null?"不明":host)+"\n画像・リンクから開いたページです。")
            .setNegativeButton("キャンセル",null)
            .setPositiveButton("開く",(d,w)->openUrl(target))
            .show();
    }
    /** Only user-initiated popups are considered. Keep their WebViews isolated. */
    private void releasePopup(WebView popup){
        if(popup==null||!popupViews.remove(popup))return;
        try{popup.stopLoading();}catch(Exception ignored){}
        if(popup.getParent() instanceof ViewGroup){
            ((ViewGroup)popup.getParent()).removeView(popup);
        }
        popup.destroy();
    }
    private void acceptPopupLink(WebView popup,String target){
        if(!popupViews.contains(popup))return;
        releasePopup(popup);
        confirmUserNavigation(target);
    }
    private String browserUrl(){
        String url=web==null?null:web.getUrl();
        return BrowserUrlRules.valid(url)&&allowed(url)?url:null;
    }
    private void refreshBookmarkButton(){
        if(bookmarkCurrentButton==null||browserStore==null)return;
        String url=browserUrl();
        bookmarkCurrentButton.setText(url!=null&&browserStore.isBookmarked(url)?"★ 保存済み":"☆ 保存");
    }
    private void bookmarkCurrentPage(){
        String url=browserUrl();
        if(url==null){display("HTTPSのページを開いてから保存してください。");return;}
        browserDialogs.saveCurrent(url,web.getTitle());
    }
    private void copyBrowserUrl(){
        String url=browserUrl();
        if(url==null){display("コピーするページURLがありません。");return;}
        ClipboardManager manager=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        manager.setPrimaryClip(ClipData.newPlainText("ShareSave URL",url));
        display("ページURLをコピーしました。");
    }
    private void shareBrowserUrl(){
        String url=browserUrl();
        if(url==null){display("共有するページURLがありません。");return;}
        Intent share=new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_TEXT,url);
        try{startActivity(Intent.createChooser(share,"URLを共有"));}
        catch(ActivityNotFoundException e){display("共有先アプリがありません。");}
    }
    private void externalBrowser(){
        String url=browserUrl();
        if(url==null){display("外部で開くページURLがありません。");return;}
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE));}
        catch(ActivityNotFoundException e){display("ブラウザアプリが見つかりません。");}
    }
    private void homepageSettings(){
        String current=browserStore.homepage();
        EditText edit=new EditText(this);
        edit.setText(current);
        edit.setTextColor(ShareSaveTheme.WHITE);
        edit.setSelectAllOnFocus(true);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        edit.setPadding(dp(16),dp(4),dp(16),dp(4));
        new AlertDialog.Builder(this).setTitle("ブラウザのホームページURL")
            .setView(edit).setNegativeButton("キャンセル",null)
            .setPositiveButton("設定",(dialog,which)->{
                String value=edit.getText().toString().trim();
                if(allowed(value)&&browserStore.setHomepage(value))display("ホームページを保存しました。");
                else display("HTTPSの正しいURLを入力してください。");
            }).show();
    }

    private boolean initialized=false;
    // Lock the currently displayed video page to defeat unsolicited redirects.
    private boolean pageLockEnabled=true;
    private String pinnedPageUrl=null;
    private Button pageLockButton;
    private Button streamButton;
    private Button freshButton;
    private Button bookmarkCurrentButton;
    private BrowserStore browserStore;
    private BrowserLibraryDialog browserDialogs;
    private final Object streamsMutex=new Object();
    private final LinkedHashMap<String,StreamCandidate> detectedStreams=new LinkedHashMap<>();
    private static final int MAX_CANDIDATES=15;
    private static class StreamCandidate {
        final String url;
        final String kind;
        final String referer;
        final String origin;
        final long foundAtMs;
        StreamCandidate(String url,String kind,String referer,String origin){
            this.url=url;this.kind=kind;this.referer=referer;this.origin=origin;
            foundAtMs=android.os.SystemClock.elapsedRealtime();
        }
    }
    private static String requestHeader(Map<String,String> headers,String key){
        if(headers==null)return null;
        for(Map.Entry<String,String> item:headers.entrySet())
            if(key.equalsIgnoreCase(item.getKey()))return item.getValue();
        return null;
    }
    private static String validReferer(String referer){
        return allowed(referer)?referer:null;
    }
    private static String validOrigin(String origin){
        if(!allowed(origin))return null;
        try {
            URI u=new URI(origin);
            String path=u.getRawPath();
            if(u.getRawQuery()!=null||u.getRawFragment()!=null||
                (path!=null&&!path.isEmpty()&&!"/".equals(path)))return null;
            return origin;
        }catch(Exception ignored){return null;}
    }
    private void resetDetectedStreams(){
        synchronized(streamsMutex){detectedStreams.clear();}
        updateStreamButton();
    }
    private void updateStreamButton(){
        int n;
        synchronized(streamsMutex){n=detectedStreams.size();}
        runOnUiThread(()->{
            if(streamButton!=null)streamButton.setText("◎ 配信候補を表示 ("+n+")");
            if(browserInfo!=null)browserInfo.setText(n>0?
                "接続中の動画配信を "+n+" 件検出しました":"動画を再生すると配信候補を検出します");
        });
    }
    private void observeMediaRequest(String url){observeMediaRequest(url,null,null);}
    private void observeMediaRequest(String url,String referer,String origin){
        if(!allowed(url))return;
        String kind=StreamUrlMatcher.mediaKind(url);
        if(kind==null)return;
        referer=validReferer(referer);
        origin=validOrigin(origin);
        synchronized(streamsMutex){
            StreamCandidate previous=detectedStreams.get(url);
            if(previous!=null){
                if(previous.referer==null&&referer!=null)
                    detectedStreams.put(url,new StreamCandidate(url,kind,referer,origin));
                return;
            }
            if(detectedStreams.size()>=MAX_CANDIDATES){
                String oldest=detectedStreams.keySet().iterator().next();
                detectedStreams.remove(oldest);
            }
            detectedStreams.put(url,new StreamCandidate(url,kind,referer,origin));
        }
        updateStreamButton();
    }
    private String candidateLabel(StreamCandidate candidate){
        try{
            URI u=new URI(candidate.url);
            String host=u.getHost();
            return candidate.kind+"  •  "+(host==null?"不明":host);
        }catch(Exception e){return candidate.kind;}
    }
    // Extract metadata only from the displayed page, without intercepting video bytes.
    private static final String PAGE_PREVIEW_SCRIPT =
        "(function(){"+
        "var out=[],vids=document.querySelectorAll('video');"+
        "for(var i=0;i<Math.min(vids.length,20);i++){"+
        "var v=vids[i],srcs=[],poster=v.poster||'',title=v.getAttribute('title')||v.getAttribute('aria-label')||'';"+
        "if(v.currentSrc)srcs.push(v.currentSrc);if(v.src)srcs.push(v.src);"+
        "var parts=v.querySelectorAll('source');for(var j=0;j<parts.length;j++){if(parts[j].src)srcs.push(parts[j].src);}"+
        "out.push({urls:srcs,poster:poster,title:title,duration:(isFinite(v.duration)&&v.duration>0?v.duration:0),width:(v.videoWidth||0),height:(v.videoHeight||0)});"+
        "}"+
        "var meta=document.querySelector('meta[property=\\\"og:image\\\"],meta[name=\\\"twitter:image\\\"]');"+
        "var pic=meta?meta.content:'';try{if(pic)pic=new URL(pic,document.baseURI).href;}catch(e){pic='';}"+
        "return {videos:out,pagePoster:pic,title:(document.title||'').slice(0,120)};"+
        "})()";

    private void selectStreamToSave(){
        display("配信候補を読み込んでいます…");
        final AtomicBoolean callbackResolved=new AtomicBoolean(false);
        final Handler handler=new Handler(Looper.getMainLooper());
        final Runnable fallback=()->{
            if(!callbackResolved.compareAndSet(false,true))return;
            ArrayList<StreamCandidate> candidates;
            synchronized(streamsMutex){candidates=new ArrayList<>(detectedStreams.values());}
            if(!candidates.isEmpty()){
                renderStreamChoices(candidates,new ArrayList<>(),"","");
                display("動画情報の応答が遅いため、検出済みURLから候補一覧を表示しました。");
            }else display("動画情報の取得に時間がかかっています。再生後にもう一度お試しください。");
        };
        handler.postDelayed(fallback,6000);
        web.evaluateJavascript(PAGE_PREVIEW_SCRIPT,result->{
            if(!callbackResolved.compareAndSet(false,true))return;
            handler.removeCallbacks(fallback);
            final ArrayList<JSONObject> videoInfo=new ArrayList<>();
            String pageTitle="";
            String fallbackPoster="";
            try{
                JSONObject info=new JSONObject(result);
                pageTitle=info.optString("title","");
                fallbackPoster=info.optString("pagePoster","");
                JSONArray videos=info.optJSONArray("videos");
                if(videos!=null){
                    for(int i=0;i<videos.length();i++){
                        JSONObject item=videos.optJSONObject(i);
                        if(item==null)continue;
                        videoInfo.add(item);
                        JSONArray urls=item.optJSONArray("urls");
                        if(urls!=null)for(int j=0;j<urls.length();j++)
                            observeMediaRequest(urls.optString(j,""));
                    }
                }
            }catch(Exception ignored){}
            final ArrayList<StreamCandidate> candidates;
            synchronized(streamsMutex){candidates=new ArrayList<>(detectedStreams.values());}
            if(candidates.isEmpty()){
                new AlertDialog.Builder(this).setTitle("配信URLが見つかりません")
                    .setMessage("動画を一度再生してからお試しください。取得できない場合は「動画を保存」でページURLからの取得も試せます。")
                    .setPositiveButton("OK",null).show();
                return;
            }
            renderStreamChoices(candidates,videoInfo,pageTitle,fallbackPoster);
        });
    }

    private void renderStreamChoices(ArrayList<StreamCandidate> candidates,
                                     ArrayList<JSONObject> videos,String pageTitle,String fallbackPoster){
        final String page=web.getUrl();
        final String userAgent=web.getSettings().getUserAgentString();
        ScrollView scroller=new ScrollView(this);
        LinearLayout list=new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12),dp(8),dp(12),dp(10));
        scroller.addView(list);
        TextView note=new TextView(this);
        note.setText("候補番号・配信元・画質ヒントを比較できます。途中3コマは各候補を押したときだけ生成します（通信が発生します）。");
        note.setTextSize(12);note.setTextColor(ShareSaveTheme.SECONDARY);
        list.addView(note,lp(-1,-2));

        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle("保存する動画を選択")
            .setView(scroller)
            .setNegativeButton("閉じる",null)
            .create();
        final ArrayList<Runnable> jobs=new ArrayList<>();

        for(int index=0;index<candidates.size();index++){
            StreamCandidate c=candidates.get(index);
            String poster=fallbackPoster;
            String title=pageTitle;
            double duration=0;
            int videoWidth=0,videoHeight=0;
            boolean imageFromVideo=false;
            for(JSONObject video:videos){
                JSONArray arr=video.optJSONArray("urls");
                boolean matched=false;
                if(arr!=null)for(int k=0;k<arr.length();k++)
                    if(c.url.equals(arr.optString(k,"")))matched=true;
                if(matched){
                    String candidateTitle=video.optString("title","");
                    if(!candidateTitle.isEmpty())title=candidateTitle;
                    String specificPoster=video.optString("poster","");
                    if(allowed(specificPoster)){
                        poster=specificPoster;
                        imageFromVideo=true;
                    }
                    duration=video.optDouble("duration",0);
                    videoWidth=video.optInt("width",0);
                    videoHeight=video.optInt("height",0);
                    break;
                }
            }
            final String imageUrl=allowed(poster)?poster:null;
            final String safePage=allowed(page)?page:null;
            final double seconds=duration;
            final int number=index+1;
            final String friendlyTitle=title.isEmpty()?"動画候補 "+number:title;
            final AtomicBoolean frameObtained=new AtomicBoolean(false);
            final String quality=StreamCandidateDescription.quality(c.url,videoWidth,videoHeight);
            LinearLayout row=new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8),dp(9),dp(8),dp(9));

            android.widget.FrameLayout art=new android.widget.FrameLayout(this);
            ImageView thumbnail=new ImageView(this);
            thumbnail.setBackgroundColor(ShareSaveTheme.SUB_BG);
            thumbnail.setImageResource(android.R.drawable.ic_media_play);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(thumbnail,new android.widget.FrameLayout.LayoutParams(-1,-1));
            TextView numberLabel=ShareSaveTheme.text(this,String.format(Locale.US,
                "%02d",number),13,true,ShareSaveTheme.WHITE);
            numberLabel.setPadding(dp(8),dp(4),dp(8),dp(4));
            numberLabel.setBackground(ShareSaveTheme.buttonBackground(this,false));
            android.widget.FrameLayout.LayoutParams numberParams=
                new android.widget.FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);
            art.addView(numberLabel,numberParams);
            row.addView(art,lp(118,96));

            LinearLayout detail=new LinearLayout(this);
            detail.setPadding(dp(12),0,0,0);
            detail.setOrientation(LinearLayout.VERTICAL);
            TextView name=new TextView(this);
            name.setText(String.format(Locale.JAPAN,"候補 %02d  %s",number,friendlyTitle));
            name.setTextSize(14);
            name.setTextColor(ShareSaveTheme.WHITE);
            name.setMaxLines(2);
            detail.addView(name,lp(-1,-2));

            TextView kind=new TextView(this);
            kind.setText(c.kind+"  •  "+quality);
            kind.setTextSize(11);
            kind.setTextColor(ShareSaveTheme.SECONDARY);
            detail.addView(kind,lp(-1,-2));
            TextView host=ShareSaveTheme.text(this,
                StreamCandidateDescription.source(c.url)+"  #"+
                StreamCandidateDescription.fingerprint(c.url),
                10,false,ShareSaveTheme.SECONDARY);
            host.setMaxLines(2);
            detail.addView(host,lp(-1,-2));

            TextView size=new TextView(this);
            size.setText("容量を確認中...");
            size.setTextSize(12);
            size.setTextColor(ShareSaveTheme.CYAN);
            detail.addView(size,lp(-1,-2));
            TextView origin=new TextView(this);
            origin.setText(imageFromVideo?"動画ポスター（候補と同一とは限りません）":
                "ページ代表画像（候補と未照合）");
            origin.setTextSize(10);
            origin.setTextColor(ShareSaveTheme.MUTED);
            detail.addView(origin,lp(-1,-2));
            Button frameButton=ShareSaveTheme.button(this,"▤ 途中の3コマを見る",false);
            frameButton.setTextSize(11);
            LinearLayout.LayoutParams frameParams=new LinearLayout.LayoutParams(-1,dp(36));
            frameParams.topMargin=dp(6);
            detail.addView(frameButton,frameParams);
            Button saveCandidateButton=ShareSaveTheme.button(this,"＋ ダウンロード予約",true);
            saveCandidateButton.setTextSize(12);
            LinearLayout.LayoutParams saveParams=new LinearLayout.LayoutParams(-1,dp(42));
            saveParams.topMargin=dp(7);
            detail.addView(saveCandidateButton,saveParams);
            final double candidateDuration=seconds;
            View.OnClickListener previewAction=v->
                showStreamFramePreview(c,candidateDuration,userAgent,
                    c.referer!=null?c.referer:safePage,number,quality,thumbnail,frameObtained);
            frameButton.setOnClickListener(previewAction);
            thumbnail.setOnClickListener(previewAction);
            row.addView(detail,new LinearLayout.LayoutParams(0,-2,1));

            row.setClickable(true);
            row.setBackground(ShareSaveTheme.panel(this,index==0));
            View.OnClickListener saveCandidateAction=v->{
                long age=android.os.SystemClock.elapsedRealtime()-c.foundAtMs;
                if(age>90000){
                    new AlertDialog.Builder(this)
                        .setTitle("配信URLが古い可能性があります")
                        .setMessage("配信URLを検出してから90秒以上経過しています。動画を再生し直して最新の配信URLを取得できます。")
                        .setPositiveButton("再取得",(d,w)->{
                            dialog.dismiss();
                            reloadAndFindLatestStreams();
                        })
                        .setNegativeButton("そのまま試す",(d,w)->{
                            dialog.dismiss();
                            saveLinkWithContext(c.url,c.referer!=null?c.referer:safePage,c.origin);
                        }).show();
                }else{
                    dialog.dismiss();
                    saveLinkWithContext(c.url,c.referer!=null?c.referer:safePage,c.origin);
                }
            };
            row.setOnClickListener(saveCandidateAction);
            saveCandidateButton.setOnClickListener(saveCandidateAction);
            list.addView(row,lp(-1,-2));
            View divider=new View(this);
            divider.setBackgroundColor(ShareSaveTheme.BG);
            list.addView(divider,lp(-1,1));

            final String caption=imageFromVideo?"動画サムネイル":"ページ代表画像（動画との一致未確認）";
            // Image and size probing are independent: show previews as soon as ready.
            jobs.add(()->{
                Bitmap bitmap=loadCachedThumbnail(imageUrl,safePage,userAgent);
                runOnUiThread(()->{
                    if(!dialog.isShowing()||isFinishing()||isDestroyed())return;
                    if(bitmap!=null&&!frameObtained.get()){
                        thumbnail.setImageBitmap(bitmap);
                        thumbnail.setContentDescription(caption);
                    }else{
                        thumbnail.setContentDescription("サムネイル未取得");
                    }
                });
            });
            // Avoid re-fetching every signed HLS/DASH playlist during preview:
            // rapid repeated requests may be rate limited by the CDN.
            if(c.kind.startsWith("HLS")||c.kind.startsWith("DASH")){
                size.setText("容量は保存後に確認（配信形式）");
            }else{
                jobs.add(()->{
                    StreamDetails.SizeInfo info=StreamDetails.inspect(c.url,c.kind,safePage,userAgent,seconds);
                    runOnUiThread(()->{
                        if(dialog.isShowing()&&!isFinishing()&&!isDestroyed())
                            size.setText(info.label());
                    });
                });
            }
        }
        dialog.show();
        // Launch asynchronous inspection only after the dialog can receive updates.
        for(Runnable job:jobs)previewPool.submit(job);
    }
    private void showStreamFramePreview(StreamCandidate c,double duration,String userAgent,
                                        String referer,int number,String quality,
                                        ImageView candidateThumb,AtomicBoolean updated){
        if(!StreamDetails.safe(c.url)){
            new AlertDialog.Builder(this).setMessage("プレビューに対応していないURLです")
                .setPositiveButton("OK",null).show();
            return;
        }
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12),dp(12),dp(12),dp(14));
        panel.setBackgroundColor(ShareSaveTheme.BG);
        TextView info=ShareSaveTheme.text(this,
            String.format(Locale.JAPAN,"候補 %02d • %s",number,quality),
            13,true,ShareSaveTheme.WHITE);
        panel.addView(info,lp(-1,-2));
        TextView hint=ShareSaveTheme.text(this,
            "動画を解析しています。3枚で最大約70秒かかる場合があります。",
            12,false,ShareSaveTheme.SECONDARY);
        panel.addView(hint,lp(-1,-2));
        ProgressBar busy=new ProgressBar(this);
        ShareSaveTheme.tintProgress(busy);
        panel.addView(busy,lp(-1,dp(45)));
        LinearLayout strip=new LinearLayout(this);
        strip.setOrientation(LinearLayout.VERTICAL);
        panel.addView(strip,lp(-1,-2));
        final AtomicBoolean cancelled=new AtomicBoolean(false);
        ScrollView previewScroll=new ScrollView(this);
        previewScroll.setFillViewport(false);
        previewScroll.addView(panel);
        AlertDialog dialog=new AlertDialog.Builder(this)
            .setTitle("動画フレームプレビュー")
            .setView(previewScroll)
            .setNegativeButton("閉じる",null)
            .create();
        dialog.setOnDismissListener(d->cancelled.set(true));
        dialog.show();
        framePreviewPool.submit(()->{
            StreamFramePreview.Result result=StreamFramePreview.extract(
                getApplicationContext(),c.url,referer,userAgent,duration,cancelled,
                (step,frame)->runOnUiThread(()->{
                    if(cancelled.get()||isFinishing()||isDestroyed())return;
                    hint.setText(step);
                    if(frame==null)return;
                    if(busy.getParent()==panel)panel.removeView(busy);
                    // Show the first successful frame without waiting for the rest.
                    if(updated.compareAndSet(false,true)){
                        candidateThumb.setImageBitmap(frame.bitmap);
                        candidateThumb.setContentDescription("動画から抽出したフレーム "+
                            StreamCandidateDescription.timeLabel(frame.timeMs));
                    }
                    LinearLayout line=new LinearLayout(this);
                    line.setOrientation(LinearLayout.VERTICAL);
                    line.setPadding(0,dp(7),0,dp(7));
                    ImageView preview=new ImageView(this);
                    preview.setImageBitmap(frame.bitmap);
                    preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    preview.setBackgroundColor(ShareSaveTheme.SUB_BG);
                    line.addView(preview,lp(-1,dp(135)));
                    TextView time=ShareSaveTheme.text(this,
                        "動画の再生位置 "+StreamCandidateDescription.timeLabel(frame.timeMs),
                        12,false,ShareSaveTheme.CYAN);
                    line.addView(time,lp(-1,-2));
                    strip.addView(line,lp(-1,-2));
                }));
            runOnUiThread(()->{
                if(cancelled.get()||isFinishing()||isDestroyed())return;
                if(busy.getParent()==panel)panel.removeView(busy);
                if(result.frames.isEmpty()){
                    hint.setText("フレーム取得失敗："+result.status+
                        "\n候補番号・配信元・画質情報から選択できます。"+
                        "通信・認証条件によりプレビューできない配信があります。");
                }else{
                    hint.setText(result.status+"（"+result.method+"）");
                }
            });
        });
    }
    private Bitmap loadCachedThumbnail(String raw,String referer,String agent){
        if(!StreamDetails.safe(raw))return null;
        synchronized(previewCache){
            if(previewCache.containsKey(raw))return previewCache.get(raw);
            // Avoid repeated image fetches when 15 candidates share one poster.
            Bitmap image=loadThumbnail(raw,referer,agent);
            if(previewCache.size()>=10)previewCache.clear();
            previewCache.put(raw,image);
            return image;
        }
    }
    private Bitmap loadThumbnail(String raw,String referer,String agent){
        if(!StreamDetails.safe(raw))return null;
        try{
            URL url=new URL(raw);
            for(int redirect=0;redirect<4;redirect++){
                if(!StreamDetails.safe(url.toString()))return null;
                HttpURLConnection c=(HttpURLConnection)url.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(4500);c.setReadTimeout(4500);
                if(agent!=null)c.setRequestProperty("User-Agent",agent);
                if(StreamDetails.safe(referer))c.setRequestProperty("Referer",referer);
                try{
                    int code=c.getResponseCode();
                    if(code>=300&&code<400){
                        String next=c.getHeaderField("Location");
                        if(next==null)return null;
                        url=new URL(url,next);continue;
                    }
                    if(code!=200||c.getContentLengthLong()>1024*1024)return null;
                    String type=c.getContentType();
                    if(type==null||!type.toLowerCase(Locale.ROOT).startsWith("image/"))return null;
                    try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                        byte[] buf=new byte[8192];int n,total=0;
                        while((n=in.read(buf))!=-1){
                            total+=n;if(total>1024*1024)return null;
                            out.write(buf,0,n);
                        }
                        byte[] image=out.toByteArray();
                        BitmapFactory.Options opts=new BitmapFactory.Options();
                        opts.inJustDecodeBounds=true;
                        BitmapFactory.decodeByteArray(image,0,image.length,opts);
                        opts.inSampleSize=1;
                        while(opts.outWidth/opts.inSampleSize>500||opts.outHeight/opts.inSampleSize>500)
                            opts.inSampleSize*=2;
                        opts.inJustDecodeBounds=false;
                        return BitmapFactory.decodeByteArray(image,0,image.length,opts);
                    }
                }finally{c.disconnect();}
            }
        }catch(Exception ignored){}
        return null;
    }
    private boolean samePage(String a,String b) {
        if(a==null||b==null)return false;
        return a.split("#",2)[0].equals(b.split("#",2)[0]);
    }

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams lp(int width,int height) {
        return new LinearLayout.LayoutParams(width,height>0?dp(height):height);
    }
    private Button button(String label) {
        Button b=new Button(this);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        return b;
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(!DownloadService.isRunning()){
            DownloadDiagnostics.recoverInterrupted(this);
            try{DownloadQueueStore.markInterrupted(this);}
            catch(Exception ignored){}
        }
        browserStore=new BrowserStore(this);
        navigationIcons=new ShareSaveNavigationIcons(this);
        browserDialogs=new BrowserLibraryDialog(this,browserStore,this::openUrl,this::refreshBookmarkButton);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ShareSaveTheme.BG);

        // Header is independent from the status bar and does not use fake PRO badges.
        LinearLayout brand=horizontal();
        brand.setPadding(dp(16),dp(7),dp(14),dp(8));
        LinearLayout titleStack=new LinearLayout(this);
        titleStack.setOrientation(LinearLayout.VERTICAL);
        TextView title=ShareSaveTheme.text(this,"ShareSave",27,true,ShareSaveTheme.WHITE);
        android.text.SpannableString wordmark=new android.text.SpannableString("ShareSave");
        wordmark.setSpan(new android.text.style.ForegroundColorSpan(ShareSaveTheme.CYAN),
            5,9,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        title.setText(wordmark);
        titleStack.addView(title);
        titleStack.addView(ShareSaveTheme.text(this,"Smart Downloader",11,false,ShareSaveTheme.CYAN));
        brand.addView(titleStack,new LinearLayout.LayoutParams(0,dp(58),1));
        Button gotoLibrary=ShareSaveTheme.button(this,"▣ 保存済み",false);
        gotoLibrary.setOnClickListener(v->openLibrary());
        brand.addView(gotoLibrary,new LinearLayout.LayoutParams(dp(113),dp(43)));
        root.addView(brand,lp(-1,77));

        // Shared URL bar; both home and browser have immediate access to it.
        LinearLayout urlCard=ShareSaveTheme.card(this);
        LinearLayout.LayoutParams urlMargin=new LinearLayout.LayoutParams(-1,-2);
        urlMargin.setMargins(dp(12),0,dp(12),dp(7));
        address=new EditText(this);
        address.setTextSize(13);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("動画URLを貼り付け");
        address.setHintTextColor(ShareSaveTheme.MUTED);
        address.setTextColor(ShareSaveTheme.WHITE);
        address.setBackground(ShareSaveTheme.input(this));
        address.setPadding(dp(12),0,dp(12),0);
        urlCard.addView(address,lp(-1,43));
        LinearLayout actions=horizontal();
        actions.setPadding(0,dp(9),0,0);
        Button paste=ShareSaveTheme.button(this,"貼り付け",false);
        paste.setOnClickListener(v->{
            ClipboardManager clip=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            if(clip!=null&&clip.hasPrimaryClip()&&clip.getPrimaryClip().getItemCount()>0)
                address.setText(clip.getPrimaryClip().getItemAt(0).coerceToText(this));
        });
        Button open=ShareSaveTheme.button(this,"開く",false);
        open.setOnClickListener(v->openUrl(address.getText().toString()));
        Button analyze=ShareSaveTheme.button(this,"配信解析",false);
        analyze.setOnClickListener(v->{showTab(1);selectStreamToSave();});
        Button save=ShareSaveTheme.button(this,"＋ 保存予約",true);
        save.setOnClickListener(v->{
            boolean found;
            synchronized(streamsMutex){found=!detectedStreams.isEmpty();}
            if(found)selectStreamToSave();
            else saveLink(currentUrl());
        });
        addWeighted(actions,paste,40,5);
        addWeighted(actions,open,40,5);
        addWeighted(actions,analyze,40,5);
        addWeighted(actions,save,40,0);
        urlCard.addView(actions,lp(-1,48));
        root.addView(urlCard,urlMargin);

        android.widget.FrameLayout content=new android.widget.FrameLayout(this);
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));

        // HOME - scrolling cards are real controls, not a baked-in screenshot.
        android.widget.ScrollView homeScroll=new android.widget.ScrollView(this);
        homeScroll.setFillViewport(true);
        homePage=new LinearLayout(this);
        homePage.setOrientation(LinearLayout.VERTICAL);
        homePage.setPadding(dp(12),0,dp(12),dp(12));
        homeScroll.addView(homePage);
        homeContainer=homeScroll;
        content.addView(homeScroll,new android.widget.FrameLayout.LayoutParams(-1,-1));

        homePage.addView(section("クイックアクセス"));
        LinearLayout features1=horizontal();
        addWeighted(features1,feature("↗","共有受信","共有リンクを取得",()->display("他アプリの共有メニューからShareSaveを選択してください。")),77,6);
        addWeighted(features1,feature("◎","配信検出","再生動画を検出",()->{showTab(1);selectStreamToSave();}),77,6);
        addWeighted(features1,feature("≡","DL一覧","状況を確認",()->showTab(2)),77,0);
        homePage.addView(features1,ShareSaveTheme.bottomMargin(this,7));
        LinearLayout features2=horizontal();
        addWeighted(features2,feature("▣","保存済み","動画を再生・削除",()->openLibrary()),77,6);
        addWeighted(features2,feature("⌁","診断","エラーログ",()->showTab(3)),77,6);
        addWeighted(features2,feature("⚙","設定","各種ツール",()->showTab(3)),77,0);
        homePage.addView(features2,ShareSaveTheme.bottomMargin(this,12));

        homePage.addView(section("↓ 進行中のダウンロード"));
        LinearLayout downloadCard=ShareSaveTheme.card(this);
        status=ShareSaveTheme.text(this,"現在実行中のダウンロードはありません",13,true,ShareSaveTheme.SECONDARY);
        status.setMaxLines(3);
        status.setTextIsSelectable(true);
        downloadCard.addView(status,ShareSaveTheme.bottomMargin(this,8));
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);progress.setVisibility(View.GONE);
        ShareSaveTheme.tintProgress(progress);
        downloadCard.addView(progress,lp(-1,8));
        stop=ShareSaveTheme.button(this,"✕ ダウンロードを中止",false);
        stop.setVisibility(View.GONE);
        stop.setOnClickListener(v->{
            DownloadService.cancelFromActivity(this);
            display("ダウンロードの中止を要求しました。");
        });
        LinearLayout.LayoutParams stopParams=ShareSaveTheme.bottomMargin(this,0);
        stopParams.topMargin=dp(10);
        stopParams.height=dp(40);
        downloadCard.addView(stop,stopParams);
        homePage.addView(downloadCard,ShareSaveTheme.bottomMargin(this,12));

        homePage.addView(section("▣ 最近の保存"));
        LinearLayout recent=ShareSaveTheme.card(this);
        recent.addView(ShareSaveTheme.text(this,
            "保存済み動画の一覧から再生・共有・削除ができます。",12,false,ShareSaveTheme.SECONDARY),
            ShareSaveTheme.bottomMargin(this,10));
        Button recentButton=ShareSaveTheme.button(this,"保存済み動画を表示  →",true);
        recentButton.setOnClickListener(v->openLibrary());
        recent.addView(recentButton,lp(-1,43));
        homePage.addView(recent,ShareSaveTheme.bottomMargin(this,10));

        // BROWSER - preserves original WebView; navigation and detection live here.
        browserPage=new LinearLayout(this);
        browserPage.setPadding(dp(12),0,dp(12),dp(6));
        browserPage.setOrientation(LinearLayout.VERTICAL);
        browserContainer=browserPage;
        content.addView(browserPage,new android.widget.FrameLayout.LayoutParams(-1,-1));
        LinearLayout browserTools=horizontal();
        Button back=ShareSaveTheme.button(this,"← 戻る",false);
        back.setOnClickListener(v->{if(web.canGoBack()){pinnedPageUrl=null;web.goBack();}});
        Button forward=ShareSaveTheme.button(this,"→ 進む",false);
        forward.setOnClickListener(v->{if(web.canGoForward())web.goForward();});
        Button refresh=ShareSaveTheme.button(this,"↻ 更新",false);
        refresh.setOnClickListener(v->reloadAndFindLatestStreams());
        bookmarkCurrentButton=ShareSaveTheme.button(this,"☆ 保存",false);
        bookmarkCurrentButton.setOnClickListener(v->bookmarkCurrentPage());
        addWeighted(browserTools,back,39,5);
        addWeighted(browserTools,forward,39,5);
        addWeighted(browserTools,refresh,39,5);
        addWeighted(browserTools,bookmarkCurrentButton,39,0);
        browserPage.addView(browserTools,ShareSaveTheme.bottomMargin(this,7));

        LinearLayout browserShortcuts=horizontal();
        String[] labels={"★ 一覧","履歴","⌂ ホーム","⧉ コピー","↗ 共有","外部"};
        Runnable[] callbacks={
            ()->browserDialogs.showBookmarks(),
            ()->browserDialogs.showHistory(),
            ()->openUrl(browserStore.homepage()),
            ()->copyBrowserUrl(),
            ()->shareBrowserUrl(),
            ()->externalBrowser()
        };
        for(int i=0;i<labels.length;i++){
            Button shortcut=ShareSaveTheme.button(this,labels[i],false);
            shortcut.setTextSize(10);
            Runnable action=callbacks[i];
            shortcut.setOnClickListener(v->action.run());
            addWeighted(browserShortcuts,shortcut,36,i==labels.length-1?0:3);
        }
        browserPage.addView(browserShortcuts,ShareSaveTheme.bottomMargin(this,7));

        browserInfo=ShareSaveTheme.text(this,"動画ページを開いて再生すると配信候補を検出します",12,false,ShareSaveTheme.SECONDARY);
        browserPage.addView(browserInfo,ShareSaveTheme.bottomMargin(this,6));
        // WebView is attached further below, after media interception setup.

        LinearLayout browserControls=horizontal();
        pageLockButton=ShareSaveTheme.button(this,"🔒 ページ固定 ON",false);
        pageLockButton.setOnClickListener(v->{
            pageLockEnabled=!pageLockEnabled;
            pinnedPageUrl=pageLockEnabled&&web!=null&&allowed(web.getUrl())?web.getUrl():null;
            pageLockButton.setText(pageLockEnabled?"🔒 ページ固定 ON":"🔓 ページ固定 OFF");
        });
        browserControls.addView(pageLockButton,new LinearLayout.LayoutParams(0,dp(39),1));
        freshButton=ShareSaveTheme.button(this,"↻ 再検出",false);
        freshButton.setOnClickListener(v->reloadAndFindLatestStreams());
        LinearLayout.LayoutParams freshParams=new LinearLayout.LayoutParams(0,dp(39),1);
        freshParams.leftMargin=dp(6);
        browserControls.addView(freshButton,freshParams);
        browserPage.addView(browserControls,ShareSaveTheme.bottomMargin(this,6));
        streamButton=ShareSaveTheme.button(this,"◎ 配信候補を表示 (0)",true);
        streamButton.setOnClickListener(v->selectStreamToSave());
        browserPage.addView(streamButton,lp(-1,44));

        // DOWNLOADS page: synchronized with the running foreground service.
        android.widget.ScrollView dlScroll=new android.widget.ScrollView(this);
        downloadsPage=new LinearLayout(this);
        downloadsPage.setOrientation(LinearLayout.VERTICAL);
        downloadsPage.setPadding(dp(12),dp(3),dp(12),dp(12));
        dlScroll.addView(downloadsPage);
        downloadsContainer=dlScroll;
        content.addView(dlScroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        downloadsPage.addView(section("ダウンロードマネージャー"));
        LinearLayout dlCard=ShareSaveTheme.card(this);
        downloadPageStatus=ShareSaveTheme.text(this,"実行中の処理はありません",15,true,ShareSaveTheme.WHITE);
        dlCard.addView(downloadPageStatus,ShareSaveTheme.bottomMargin(this,13));
        downloadPageProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        downloadPageProgress.setVisibility(View.GONE);
        downloadPageProgress.setMax(100);
        ShareSaveTheme.tintProgress(downloadPageProgress);
        dlCard.addView(downloadPageProgress,lp(-1,8));
        Button cancelDl=ShareSaveTheme.button(this,"✕ 中止",false);
        cancelDl.setText("✕ 現在の1件を中止");
        cancelDl.setOnClickListener(v->DownloadService.cancelFromActivity(this));
        LinearLayout.LayoutParams cancelParams=ShareSaveTheme.bottomMargin(this,0);
        cancelParams.topMargin=dp(12);cancelParams.height=dp(42);
        dlCard.addView(cancelDl,cancelParams);
        downloadsPage.addView(dlCard,ShareSaveTheme.bottomMargin(this,12));

        downloadsPage.addView(section("許可済みHLSストリーミング保存"));
        LinearLayout liveCard=ShareSaveTheme.card(this);
        liveCard.addView(ShareSaveTheme.text(this,
            "配信元が X-ShareSave-Recording: allowed を返す非暗号化HTTPS HLSメディアプレイリスト専用。最長120分、MP4優先（非対応時はTS）。画面録画は行いません。",
            12,false,ShareSaveTheme.SECONDARY));
        Button liveStart=ShareSaveTheme.button(this,"↓ ストリーミング保存開始",true);
        liveStart.setOnClickListener(v->showAuthorizedLiveDialog());
        liveCard.addView(liveStart,ShareSaveTheme.bottomMargin(this,8));
        Button liveEnd=ShareSaveTheme.button(this,"■ 取得停止・保存",false);
        liveEnd.setOnClickListener(v->DownloadService.stopLiveFromActivity(this));
        liveCard.addView(liveEnd,lp(-1,44));
        downloadsPage.addView(liveCard,ShareSaveTheme.bottomMargin(this,12));

        downloadsPage.addView(section("予約ダウンロードキュー"));
        downloadQueueCount=ShareSaveTheme.text(this,"予約を読み込み中…",
            13,true,ShareSaveTheme.CYAN);
        downloadsPage.addView(downloadQueueCount,ShareSaveTheme.bottomMargin(this,5));
        downloadQueueNotice=ShareSaveTheme.text(this,"予約を登録順に保存します。",
            11,false,ShareSaveTheme.SECONDARY);
        downloadsPage.addView(downloadQueueNotice,ShareSaveTheme.bottomMargin(this,8));
        resumeQueueButton=ShareSaveTheme.button(this,"▶ 待機キューの保存を再開",true);
        resumeQueueButton.setOnClickListener(v->resumeDownloadQueue());
        resumeQueueButton.setVisibility(View.GONE);
        downloadsPage.addView(resumeQueueButton,ShareSaveTheme.bottomMargin(this,8));
        downloadQueueItems=new LinearLayout(this);
        downloadQueueItems.setOrientation(LinearLayout.VERTICAL);
        downloadsPage.addView(downloadQueueItems,ShareSaveTheme.bottomMargin(this,10));
        Button clearHistory=ShareSaveTheme.button(this,"履歴を消去（予約は保持）",false);
        clearHistory.setOnClickListener(v->{
            DownloadQueueStore.clearHistory(this);
            queueRenderSignature="";
            refreshDownloadQueueUi();
        });
        downloadsPage.addView(clearHistory,ShareSaveTheme.bottomMargin(this,12));

        Button completed=ShareSaveTheme.button(this,"✓ 完了した動画を表示",true);
        completed.setOnClickListener(v->openLibrary());
        downloadsPage.addView(completed,ShareSaveTheme.bottomMargin(this,8));
        Button importVideo=ShareSaveTheme.button(this,"＋ 動画ファイルを取り込む",false);
        importVideo.setOnClickListener(v->chooseLocalVideos());
        downloadsPage.addView(importVideo,lp(-1,46));
        downloadsPage.addView(ShareSaveTheme.text(this,
            "端末内の保存済み動画をShareSaveにコピーします。元のファイルは変更しません。",
            12,false,ShareSaveTheme.SECONDARY));

        // SETTINGS - diagnostics and manual engine updates.
        android.widget.ScrollView settingsScroll=new android.widget.ScrollView(this);
        settingsPage=new LinearLayout(this);
        settingsPage.setOrientation(LinearLayout.VERTICAL);
        settingsPage.setPadding(dp(12),0,dp(12),dp(12));
        settingsScroll.addView(settingsPage);
        settingsContainer=settingsScroll;
        content.addView(settingsScroll,new android.widget.FrameLayout.LayoutParams(-1,-1));
        settingsPage.addView(section("診断・ツール"));
        LinearLayout diagnostics=ShareSaveTheme.card(this);
        Button showError=ShareSaveTheme.button(this,"⌁ ダウンロード診断・コピー",false);
        showError.setOnClickListener(v->{
            SharedPreferences p=DownloadService.state(this);
            String summary=p.getString("error_summary","");
            String cause=p.getString("error_type","");
            String recovery=p.getString("recovery_hint","");
            String details=p.getString("error_detail","");
            String phase=p.getString("debug_stage","未記録");
            String preflight=p.getString("preflight_result","未確認");
            String core=p.getString("engine_core_version","未確認");
            String mode=p.getString("hls_save_mode","未記録");
            String strategy=p.getString("download_strategy","未記録");
            long space=PendingVideoStore.freeSpaceForMedia(this);
            String freeSpace=space>=0?StreamDetails.formatBytes(space):"取得不可";
            String lastLine=p.getString("debug_last_line","まだ出力がありません");
            String warning=p.getString("debug_warning","");
            long started=p.getLong("debug_started_at",0);
            long seconds=started>0?Math.max(0,(System.currentTimeMillis()-started)/1000):0;
            if(details.isEmpty())details="処理中または詳細ログがまだありません。";
            final String copyText="ShareSaveの診断情報\n"+
                "経過時間: "+seconds+" 秒\n"+"段階: "+phase+"\n"+
                "配信先HTTP確認: "+preflight+"\n"+"yt-dlp本体: "+core+"\n"+
                "保存方式: "+mode+"\n"+
                "取得方式: "+strategy+"\n"+
                "端末の空き容量: "+freeSpace+"\n"+
                "最終出力: "+lastLine+"\n"+
                (warning.isEmpty()?"":"警告: "+warning+"\n")+
                "エラー概要: "+summary+"\n"+
                (cause.isEmpty()?"":"判定: "+cause+"\n")+
                (recovery.isEmpty()?"":"推奨対応: "+recovery+"\n")+
                "詳細:\n"+details;
            TextView report=ShareSaveTheme.text(this,copyText,12,false,ShareSaveTheme.WHITE);
            report.setTextIsSelectable(true);
            report.setPadding(dp(14),dp(12),dp(14),dp(12));
            ScrollView scroll=new ScrollView(this);scroll.addView(report);
            new AlertDialog.Builder(this).setTitle("ダウンロード診断")
                .setView(scroll).setPositiveButton("コピー",(d,which)->{
                    ClipboardManager clip=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    clip.setPrimaryClip(ClipData.newPlainText("ShareSave diagnostics",copyText));
                    display("診断情報をコピーしました。");
                }).setNegativeButton("閉じる",null).show();
        });
        diagnostics.addView(showError,ShareSaveTheme.bottomMargin(this,9));
        Button history=ShareSaveTheme.button(this,"失敗履歴（最大30件）・コピー",false);
        history.setOnClickListener(v->{
            final String report=DownloadDiagnostics.report(this);
            TextView view=ShareSaveTheme.text(this,report,12,false,ShareSaveTheme.WHITE);
            view.setTextIsSelectable(true);
            view.setPadding(dp(14),dp(12),dp(14),dp(12));
            ScrollView scroll=new ScrollView(this);scroll.addView(view);
            new AlertDialog.Builder(this).setTitle("ダウンロード失敗履歴")
                .setView(scroll).setPositiveButton("コピー",(dialog,which)->{
                    ClipboardManager clip=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    clip.setPrimaryClip(ClipData.newPlainText("ShareSave failure history",report));
                }).setNegativeButton("閉じる",null).show();
        });
        diagnostics.addView(history,ShareSaveTheme.bottomMargin(this,9));
        Button updateEngine=ShareSaveTheme.button(this,"↻ yt-dlp本体の更新",false);
        updateEngine.setOnClickListener(v->{
            try{
                startForegroundService(new Intent(this,DownloadService.class)
                    .setAction(DownloadService.ACTION_UPDATE));
                display("動画取得エンジンの更新を確認しています…");
            }catch(Exception e){display("更新開始に失敗: "+e.getMessage());}
        });
        diagnostics.addView(updateEngine,lp(-1,44));
        settingsPage.addView(diagnostics,ShareSaveTheme.bottomMargin(this,12));
        LinearLayout browserSettings=ShareSaveTheme.card(this);
        Button homeSettings=ShareSaveTheme.button(this,"⌂ ホームページURLを設定",false);
        homeSettings.setOnClickListener(v->homepageSettings());
        browserSettings.addView(homeSettings,new LinearLayout.LayoutParams(-1,dp(45)));
        settingsPage.addView(section("ブラウザ設定"));
        settingsPage.addView(browserSettings,ShareSaveTheme.bottomMargin(this,12));
        settingsPage.addView(section("動画の保存形式"));
        LinearLayout formatCard=ShareSaveTheme.card(this);
        android.widget.CheckBox fastHls=new android.widget.CheckBox(this);
        fastHls.setText("HLS互換保存（重いMP4修復のみ省略）");
        fastHls.setTextColor(ShareSaveTheme.WHITE);
        fastHls.setTextSize(14);
        fastHls.setButtonTintList(android.content.res.ColorStateList.valueOf(ShareSaveTheme.CYAN));
        fastHls.setChecked(DownloadService.state(this).getBoolean("hls_fast_save",true));
        fastHls.setOnCheckedChangeListener((button,checked)->{
            DownloadService.state(this).edit().putBoolean("hls_fast_save",checked).apply();
            display(checked?"次回から従来の取得方式で保存し、最終MP4修復のみ省略します。":
                "次回からMP4修復を含む従来方式で保存します。");
        });
        formatCard.addView(fastHls);
        formatCard.addView(ShareSaveTheme.text(this,
            "推奨：ON。従来の動画取得方式を維持し、2GB超の動画で停止したMP4修復工程だけを省略します。"+
            "保存されるTS形式は一部のプレイヤーで再生できない場合があります。"+
            "設定変更は次のダウンロードから適用します。",
            12,false,ShareSaveTheme.SECONDARY));
        settingsPage.addView(formatCard,ShareSaveTheme.bottomMargin(this,12));
        settingsPage.addView(section("取得済みファイルの復旧"));
        LinearLayout recoveryCard=ShareSaveTheme.card(this);
        TextView pendingInfo=ShareSaveTheme.text(this,
            "保存待ち "+PendingVideoStore.count(this)+" 件 / "+
            StreamDetails.formatBytes(PendingVideoStore.pendingBytes(this)),
            12,false,ShareSaveTheme.SECONDARY);
        recoveryCard.addView(pendingInfo,ShareSaveTheme.bottomMargin(this,8));
        Button recoverVideo=ShareSaveTheme.button(this,"↺ 保存待ち・残存動画を復旧",true);
        recoverVideo.setOnClickListener(v->{
            if(DownloadService.isRunning()){
                display("動画保存中です。終了後に復旧を実行してください。");return;
            }
            new AlertDialog.Builder(this).setTitle("取得済み動画を復旧")
                .setMessage("端末内の保存待ち動画や、以前の変換が停止して残っているHLSデータを探して保存します。"+
                    "残存ファイルは途中までの可能性があります。追加の空き容量も必要です。")
                .setNegativeButton("キャンセル",null)
                .setPositiveButton("復旧する",(dialog,which)->{
                    try{
                        Intent i=new Intent(this,DownloadService.class).setAction(DownloadService.ACTION_RECOVER);
                        startForegroundService(i);
                        showTab(2);
                        display("保存待ちファイルを確認しています…");
                    }catch(Exception e){display("復旧を開始できません: "+e.getMessage());}
                }).show();
        });
        recoveryCard.addView(recoverVideo,ShareSaveTheme.bottomMargin(this,8));
        Button clearPending=ShareSaveTheme.button(this,"✕ 保留データを削除",false);
        clearPending.setTextColor(ShareSaveTheme.RED);
        clearPending.setOnClickListener(v->
            new AlertDialog.Builder(this).setTitle("保留動画を完全に削除")
                .setMessage("保留された動画ファイルを完全に削除します。保存済み動画には影響しません。")
                .setNegativeButton("キャンセル",null)
                .setPositiveButton("削除",(d,w)->{
                    if(DownloadService.isRunning()){
                        display("処理中のため、終了後に削除してください。");return;
                    }
                    int count=PendingVideoStore.deletePending(this);
                    pendingInfo.setText("保留データ削除: "+count+" 件");
                }).show());
        recoveryCard.addView(clearPending,new LinearLayout.LayoutParams(-1,dp(43)));
        settingsPage.addView(recoveryCard,ShareSaveTheme.bottomMargin(this,12));
        settingsPage.addView(ShareSaveTheme.text(this,
            "ShareSave 1.4.9 — 保存先 Movies/ShareSave\n動画の保存と通信の安全性を優先します。",
            12,false,ShareSaveTheme.SECONDARY));

        // Bottom navigation; every visible button has an active destination.
        LinearLayout navigation=horizontal();
        navigation.setPadding(dp(3),dp(3),dp(3),dp(3));
        navigation.setBackground(ShareSaveTheme.input(this));
        navHome=ShareSaveTheme.button(this,"ホーム",false);
        navBrowser=ShareSaveTheme.button(this,"ブラウザ",false);
        navDownload=ShareSaveTheme.button(this,"DL管理",false);
        navLibrary=ShareSaveTheme.button(this,"動画一覧",false);
        navSettings=ShareSaveTheme.button(this,"設定",false);
        for(Button nav:new Button[]{navHome,navBrowser,navDownload,navLibrary,navSettings}){
            nav.setTextSize(10);
            addWeighted(navigation,nav,66,0);
        }
        navHome.setOnClickListener(v->showTab(0));
        navBrowser.setOnClickListener(v->showTab(1));
        navDownload.setOnClickListener(v->showTab(2));
        navLibrary.setOnClickListener(v->openLibrary());
        navSettings.setOnClickListener(v->showTab(3));
        root.addView(navigation,lp(-1,74));
        web=new WebView(this);
        WebSettings s=web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        // true + reject onCreateWindow prevents target=_blank from replacing this page.
        s.setSupportMultipleWindows(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        // Observe requests without replacing, replaying, or caching WebView responses.
        ServiceWorkerController.getInstance().setServiceWorkerClient(new ServiceWorkerClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest request){
                if("GET".equalsIgnoreCase(request.getMethod()))
                    observeMediaRequest(request.getUrl().toString(),
                        requestHeader(request.getRequestHeaders(),"Referer"),
                        requestHeader(request.getRequestHeaders(),"Origin"));
                return null;
            }
        });
        web.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                if("GET".equalsIgnoreCase(request.getMethod()))
                    observeMediaRequest(request.getUrl().toString(),
                        requestHeader(request.getRequestHeaders(),"Referer"),
                        requestHeader(request.getRequestHeaders(),"Origin"));
                return null; // preserve original playback and headers
            }
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r) {
                if(!r.isForMainFrame())return false;
                String next=r.getUrl().toString();
                if(!allowed(next)){
                    display("安全なHTTPSの公開ページ以外は開けません。");
                    return true;
                }
                BrowserNavigationPolicy.Decision decision=BrowserNavigationPolicy.decide(
                    pinnedPageUrl,next,pageLockEnabled,r.hasGesture(),r.isRedirect());
                if(decision==BrowserNavigationPolicy.Decision.BLOCK){
                    display("ページ固定中：自動的な別サイトへの転送をブロックしました。");
                    return true;
                }
                if(decision==BrowserNavigationPolicy.Decision.CONFIRM){
                    // Explicit image/link tap to a different host: show destination.
                    confirmUserNavigation(next);
                    return true;
                }
                return false;
            }
            @Override public void onPageFinished(WebView w,String url) {
                if(allowed(url)) {
                    address.setText(url);
                    if(pageLockEnabled&&pinnedPageUrl==null)pinnedPageUrl=url;
                    if(BrowserUrlRules.valid(url))browserStore.recordVisit(url,w.getTitle());
                    refreshBookmarkButton();
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onReceivedTitle(WebView view,String title){
                super.onReceivedTitle(view,title);
                String url=view.getUrl();
                if(BrowserUrlRules.valid(url)&&allowed(url))
                    browserStore.recordVisit(url,title);
                refreshBookmarkButton();
            }
            @Override public boolean onCreateWindow(WebView view,boolean isDialog,
                                                      boolean isUserGesture,android.os.Message resultMsg){
                if(!isUserGesture || resultMsg==null ||
                    !(resultMsg.obj instanceof WebView.WebViewTransport)){
                    // Preserve protection against scripted ad popups.
                    return false;
                }
                final WebView popup=new WebView(MainActivity.this);
                popupViews.add(popup);
                popup.setVisibility(View.INVISIBLE);
                WebSettings popupSettings=popup.getSettings();
                popupSettings.setJavaScriptEnabled(false);
                popupSettings.setAllowFileAccess(false);
                popupSettings.setAllowContentAccess(false);
                popupSettings.setSupportMultipleWindows(false);
                popupSettings.setDomStorageEnabled(false);
                popup.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){
                        if(!r.isForMainFrame())return true;
                        String target=r.getUrl().toString();
                        if("about:blank".equalsIgnoreCase(target))return false;
                        acceptPopupLink(popup,target);
                        return true;
                    }
                    @Override public void onPageStarted(WebView v,String url,Bitmap icon){
                        if(url!=null && !"about:blank".equalsIgnoreCase(url)){
                            acceptPopupLink(popup,url);
                        }
                    }
                });
                // Android requires the child WebView in the view hierarchy.
                browserPage.addView(popup,new LinearLayout.LayoutParams(dp(1),dp(1)));
                WebView.WebViewTransport transport=(WebView.WebViewTransport)resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                // A blank popup is discarded rather than retained indefinitely.
                downloadUiHandler.postDelayed(()->releasePopup(popup),12000);
                return true;
            }
            @Override public void onCloseWindow(WebView window){
                releasePopup(window);
            }
        });
        web.setDownloadListener((url,ua,disposition,mime,size)->{
            if(allowed(url)&&(directMedia(url)||mime!=null&&(mime.startsWith("video/")||mime.startsWith("image/"))))
                saveLink(url);
        });
        // Attach the functioning existing WebView inside its dedicated browser tab.
        browserPage.addView(web,3,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        SafeWindowLayout.apply(this,root,true);
        showTab(0);
        // Android 13+: optional permission, so progress appears in the notification shade.
        if(Build.VERSION.SDK_INT>=33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=
                android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},908);
        }
        receive(getIntent());
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receive(intent);
    }
    @Override public void onBackPressed() {
        if(selectedTab==1&&web.canGoBack()){pinnedPageUrl=null;web.goBack();}
        else if(selectedTab!=0)showTab(0);
        else super.onBackPressed();
    }
    @Override protected void onResume(){
        super.onResume();
        downloadUiHandler.removeCallbacks(updateDownloadUi);
        downloadUiHandler.post(updateDownloadUi);
    }
    @Override protected void onPause(){
        downloadUiHandler.removeCallbacks(updateDownloadUi);
        super.onPause();
    }
    @Override protected void onDestroy() {
        // DownloadService remains alive when this screen is closed.
        downloadUiHandler.removeCallbacks(updateDownloadUi);
        previewPool.shutdownNow();
        framePreviewPool.shutdownNow();
        for(WebView popup:new ArrayList<>(popupViews))releasePopup(popup);
        web.stopLoading();
        web.destroy();
        super.onDestroy();
    }
    private void display(String text) {runOnUiThread(()->status.setText(text));}
    private String urlIn(String raw) {
        if(raw==null)return null;
        Matcher m=HTTPS.matcher(raw.trim());
        return m.find()?m.group().replaceAll("[),.;。]+$",""):null;
    }
    private String currentUrl() {
        String typed=urlIn(address.getText().toString());
        return typed!=null?typed:web.getUrl();
    }
    private void reloadAndFindLatestStreams(){
        if(web==null||!allowed(web.getUrl())){
            display("動画ページを開いてから更新してください。");return;
        }
        pinnedPageUrl=null;
        resetDetectedStreams();
        web.reload();
        display("動画ページを更新しました。再生後、最新の配信候補を選んでください。");
    }
    private void openUrl(String raw) {
        String url=urlIn(raw);
        if(!allowed(url)){display("公開HTTPSのURLを入力してください。");return;}
        // Manual URL entry is trusted; pin once this page has loaded.
        pinnedPageUrl=null;
        resetDetectedStreams();
        address.setText(url);web.loadUrl(url);
        refreshBookmarkButton();
        showTab(1);
        display("動画を再生すると候補が検出されます。");
    }
    private static boolean allowed(String s) {
        try {
            if(s==null||s.length()>8192)return false;
            URI u=new URI(s);
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getUserInfo()!=null)return false;
            String h=u.getHost();
            if(h==null)return false;
            h=h.toLowerCase(Locale.ROOT);
            if(h.equals("localhost")||h.endsWith(".local")||h.endsWith(".localhost")||
                h.endsWith(".internal")||h.endsWith(".test")||h.endsWith(".invalid"))return false;
            if(h.contains(":")||h.matches("[0-9.]+")) {
                InetAddress a=InetAddress.getByName(h);
                if(a.isAnyLocalAddress()||a.isLoopbackAddress()||a.isSiteLocalAddress()||
                   a.isLinkLocalAddress()||a.isMulticastAddress())return false;
            }
            return true;
        } catch(Exception e){return false;}
    }
    private static boolean directMedia(String raw) {
        try {
            String p=new URI(raw).getPath().toLowerCase(Locale.ROOT);
            for(String ext:new String[]{".mp4",".webm",".mov",".m4v",".jpg",".jpeg",".png",".webp",".gif",".heic"})
                if(p.endsWith(ext))return true;
        }catch(Exception ignored){}
        return false;
    }
    private void receive(Intent intent) {
        if(intent==null)return;
        String action=intent.getAction();
        if(Intent.ACTION_SEND.equals(action)||Intent.ACTION_SEND_MULTIPLE.equals(action)){
            CharSequence text=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            String url=urlIn(text==null?null:text.toString());
            ArrayList<Uri> images=new ArrayList<>();
            if(Intent.ACTION_SEND.equals(action)){
                Uri first=(Uri)intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if(first!=null)images.add(first);
            }else{
                ArrayList<Uri> list=intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if(list!=null)images.addAll(list);
            }
            if(url!=null){address.setText(url);openUrl(url);}
            if(!images.isEmpty())saveStreams(images);
            else if(url!=null)saveLink(url);
        }
    }
    private void chooseLocalVideos(){
        if(DownloadService.isRunning()){
            display("他の保存処理が終了してから取り込んでください。");
            return;
        }
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{startActivityForResult(picker,REQUEST_IMPORT_VIDEO);}
        catch(ActivityNotFoundException e){display("ファイル選択アプリが見つかりません。");}
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=REQUEST_IMPORT_VIDEO||resultCode!=RESULT_OK||data==null)return;
        LinkedHashSet<Uri> chosen=new LinkedHashSet<>();
        ClipData clips=data.getClipData();
        if(clips!=null)for(int i=0;i<clips.getItemCount();i++){
            Uri uri=clips.getItemAt(i).getUri();
            if(uri!=null&&"content".equals(uri.getScheme()))chosen.add(uri);
        }
        Uri single=data.getData();
        if(single!=null&&"content".equals(single.getScheme()))chosen.add(single);
        if(chosen.isEmpty()){display("動画ファイルが選択されていません。");return;}
        ArrayList<Uri> videos=new ArrayList<>();
        try{
            for(Uri uri:chosen){
                String mime=getContentResolver().getType(uri);
                if(mime==null||!mime.startsWith("video/")){
                    display("動画形式を確認できないファイルが含まれています。");
                    return;
                }
                videos.add(uri);
            }
        }catch(Exception e){display("選択したファイルを読み取れません。");return;}
        showTab(2);
        saveStreams(videos);
    }
    private void saveStreams(ArrayList<Uri> streams) {
        if(streams==null||streams.isEmpty())return;
        if(DownloadService.isRunning()){
            display("既にダウンロード中です。完了後にもう一度お試しください。");
            return;
        }
        Intent service=new Intent(this,DownloadService.class)
            .setAction(DownloadService.ACTION_SHARE)
            .putParcelableArrayListExtra(DownloadService.EXTRA_URIS,streams);
        // Forward the URI grant to the service when invoked via Android Sharesheet.
        android.content.ClipData clips=null;
        for(Uri uri:streams){
            if(clips==null)clips=android.content.ClipData.newUri(
                getContentResolver(),"Shared media",uri);
            else clips.addItem(new android.content.ClipData.Item(uri));
        }
        if(clips!=null){
            service.setClipData(clips);
            service.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try{
            startForegroundService(service);
            display("バックグラウンドで共有ファイルを保存します。");
        }catch(Exception e){display("保存を開始できませんでした: "+e.getMessage());}
    }
    private void showAuthorizedLiveDialog(){
        if(DownloadService.isRunning()){display("他の保存処理が終了してから取得を開始してください。");return;}
        android.widget.EditText input=new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://…/live.m3u8");
        new AlertDialog.Builder(this).setTitle("保存許可済みHLS")
            .setMessage("自身が管理する配信、または保存が明示的に許可されている配信のみ入力してください。配信元の許可ヘッダーを検査します。")
            .setView(input).setNegativeButton("キャンセル",null)
            .setPositiveButton("許可を確認して保存",(dialog,which)->{
                String url=input.getText().toString().trim();
                try{
                    LiveHlsPlaylist.validateManifestUrl(url);
                    if(DownloadService.isRunning()){display("他の処理が実行中です。");return;}
                    startForegroundService(new Intent(this,DownloadService.class)
                        .setAction(DownloadService.ACTION_RECORD_LIVE).putExtra(DownloadService.EXTRA_URL,url));
                    showTab(2);
                }catch(Exception e){display("取得開始に失敗: "+DownloadErrorText.scrub(e.getMessage()));}
            }).show();
    }
    private void saveLink(String raw){
        saveLinkWithContext(raw,null,null);
    }
    private void saveLinkWithContext(String raw,String ref){
        saveLinkWithContext(raw,ref,null);
    }
    private void saveLinkWithContext(String raw,String ref,String origin){
        String url=urlIn(raw);
        if(!allowed(url)){display("保存には公開HTTPSのURLが必要です。");return;}
        String referer=validReferer(ref);
        String mediaCookie=CookieManager.getInstance().getCookie(url);
        String refCookie=referer==null?null:CookieManager.getInstance().getCookie(referer);
        Intent service=new Intent(this,DownloadService.class)
            .setAction(DownloadService.ACTION_DOWNLOAD)
            .putExtra(DownloadService.EXTRA_URL,url)
            .putExtra(DownloadService.EXTRA_REFERER,referer)
            .putExtra(DownloadService.EXTRA_UA,web.getSettings().getUserAgentString())
            .putExtra(DownloadService.EXTRA_ORIGIN,validOrigin(origin))
            .putExtra(DownloadService.EXTRA_MEDIA_COOKIE,mediaCookie)
            .putExtra(DownloadService.EXTRA_REFERER_COOKIE,refCookie);
        try{
            startForegroundService(service);
            // Enqueue even if a different video is downloading. The service
            // accepts requests FIFO and never starts a parallel transfer.
            showTab(2);
            display("予約を受け付けています。DL管理で順番と結果を確認してください。");
            if(downloadPageStatus!=null&&!DownloadService.isRunning())
                downloadPageStatus.setText("予約した動画の開始を確認しています…");
            queueRenderSignature="";
            refreshDownloadQueueUi();
        }catch(Exception e){display("ダウンロードを開始できませんでした: "+e.getMessage());}
    }
}
