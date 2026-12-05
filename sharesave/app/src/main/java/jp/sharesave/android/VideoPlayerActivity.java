package jp.sharesave.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.graphics.Insets;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

/**
 * Local video player with a persistent seek bar, rotation-triggered immersive
 * landscape, and manual full-screen toggle. In-place orientation changes keep
 * the VideoView rather than restarting playback on every sensor rotation.
 */
public class VideoPlayerActivity extends Activity {
    static final String EXTRA_URI="jp.sharesave.android.VIDEO_URI";
    static final String EXTRA_TITLE="jp.sharesave.android.VIDEO_TITLE";
    private VideoView video;
    private ZoomVideoLayout videoArea;
    private Button zoomReset;
    private FrameLayout root;
    private LinearLayout header,controls;
    private WindowInsets playerInsets;
    private boolean touching=false,overlayVisible=true;
    private final Runnable hideOverlay=this::hideOverlayIfIdle;
    private void hideOverlayIfIdle(){
        if(PlayerOverlayPolicy.canHide(displayMode!=null&&displayMode.fullscreen(),
                prepared&&video!=null&&video.isPlaying(),touching||dragging))
            setOverlayVisible(false);
    }
    private Button playPause;
    private Button fullScreenButton;
    private SeekBar seek;
    private TextView currentTime;
    private TextView totalTime;
    private Uri mediaUri;
    private boolean prepared=false,dragging=false;
    private PlayerDisplayMode displayMode;
    private boolean resumeAfterPause=false;
    private int pendingPosition=0;
    private final Handler ticker=new Handler(Looper.getMainLooper());
    private final Runnable updateProgress=new Runnable(){
        @Override public void run(){
            if(video!=null&&prepared){
                if(!dragging){
                    int duration=Math.max(0,video.getDuration());
                    int pos=Math.max(0,video.getCurrentPosition());
                    seek.setMax(Math.max(1,duration));
                    seek.setProgress(Math.min(pos,seek.getMax()));
                    currentTime.setText(formatTime(pos));
                    totalTime.setText(formatTime(duration));
                }
                updatePlayButton();
            }
            ticker.postDelayed(this,400);
        }
    };

    private int dp(int n){
        return (int)(n*getResources().getDisplayMetrics().density+0.5f);
    }
    static String formatTime(long milliseconds){
        if(milliseconds<0)milliseconds=0;
        long sec=milliseconds/1000;
        long hour=sec/3600;
        long minute=(sec/60)%60;
        long second=sec%60;
        if(hour>0)return String.format(java.util.Locale.US,
                "%d:%02d:%02d",hour,minute,second);
        return String.format(java.util.Locale.US,"%02d:%02d",minute,second);
    }
    private GradientDrawable shade(int color,int radius){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);bg.setCornerRadius(dp(radius));return bg;
    }
    private Button control(String label){
        Button b=new Button(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setMinHeight(dp(44));
        b.setBackground(ShareSaveTheme.buttonBackground(this,false));
        return b;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        if(state!=null){
            pendingPosition=state.getInt("play_position",0);

        }
        boolean landscape=isLandscape();
        displayMode=new PlayerDisplayMode(landscape);
        if(state!=null && state.getBoolean("display_landscape",landscape)==landscape)
            displayMode.restoreOverride(state.getInt("display_override",0));
        String raw=getIntent().getStringExtra(EXTRA_URI);
        if(raw==null||!raw.startsWith("content://media/")){
            finish();return;
        }
        mediaUri=Uri.parse(raw);
        // The old working ShareSave player placed VideoView in its own
        // measured layout. Do not paint the SurfaceView itself black:
        // an opaque View background can conceal its decoded video layer.
        root=new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        WindowManager.LayoutParams windowAttrs=getWindow().getAttributes();
        windowAttrs.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(windowAttrs);

        video=new VideoView(this);
        video.setBackground(null);
        video.setKeepScreenOn(true);

        header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setPadding(dp(8),dp(4),dp(8),dp(4));
        header.setBackgroundColor(ShareSaveTheme.CARD);
        Button back=control("← 一覧");
        back.setOnClickListener(v->finish());
        header.addView(back,new LinearLayout.LayoutParams(dp(94),dp(46)));

        TextView name=new TextView(this);
        name.setText(getIntent().getStringExtra(EXTRA_TITLE));
        name.setTextSize(14);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setTextColor(Color.WHITE);
        name.setPadding(dp(10),0,dp(8),0);
        header.addView(name,new LinearLayout.LayoutParams(0,dp(48),1));

        Button external=control("外部で再生");
        external.setOnClickListener(v->openExternally());
        header.addView(external,new LinearLayout.LayoutParams(dp(110),dp(46)));
        // Keep the same VideoView in a single viewport. Fullscreen panels are
        // sibling overlays, never resize the video when they hide or appear.
        videoArea=new ZoomVideoLayout(this,video);
        if(state!=null)videoArea.restoreZoom(state.getFloat("video_zoom",1f),
            state.getFloat("video_center_x",0.5f),state.getFloat("video_center_y",0.5f));
        root.addView(videoArea,new FrameLayout.LayoutParams(-1,-1));
        root.addView(header,new FrameLayout.LayoutParams(-1,dp(58),Gravity.TOP));

        controls=new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(12),dp(10),dp(12),dp(12));
        controls.setBackgroundColor(ShareSaveTheme.SUB_BG);
        LinearLayout timeline=new LinearLayout(this);
        timeline.setOrientation(LinearLayout.HORIZONTAL);
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        currentTime=new TextView(this);
        currentTime.setText("00:00");
        currentTime.setTextSize(12);
        currentTime.setTextColor(Color.WHITE);
        timeline.addView(currentTime,new LinearLayout.LayoutParams(dp(50),dp(40)));
        seek=new SeekBar(this);
        seek.setMax(1);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(ShareSaveTheme.CYAN));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(ShareSaveTheme.BLUE));
        seek.setProgress(0);
        seek.setContentDescription("動画の再生位置");
        timeline.addView(seek,new LinearLayout.LayoutParams(0,dp(48),1));
        totalTime=new TextView(this);
        totalTime.setText("00:00");
        totalTime.setTextSize(12);
        totalTime.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        totalTime.setTextColor(Color.WHITE);
        timeline.addView(totalTime,new LinearLayout.LayoutParams(dp(58),dp(40)));
        controls.addView(timeline,new LinearLayout.LayoutParams(-1,dp(50)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onStartTrackingTouch(SeekBar bar){dragging=true;}
            @Override public void onProgressChanged(SeekBar bar,int value,boolean fromUser){
                if(fromUser)currentTime.setText(formatTime(value));
            }
            @Override public void onStopTrackingTouch(SeekBar bar){
                int target=bar.getProgress();
                pendingPosition=target;
                if(prepared){
                    video.seekTo(target);
                    if(!video.isPlaying())resumeAfterPause=false;
                }
                dragging=false;
                scheduleOverlayHide();
            }
        });

        LinearLayout actions=new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        playPause=control("▶ 再生");
        playPause.setOnClickListener(v->{
            if(!prepared)return;
            if(video.isPlaying()){video.pause();resumeAfterPause=false;}
            else{video.start();resumeAfterPause=true;}
            updatePlayButton();
            showOverlay();
        });
        LinearLayout.LayoutParams playParams=new LinearLayout.LayoutParams(0,dp(46),1);
        playParams.setMargins(0,0,dp(8),0);
        actions.addView(playPause,playParams);

        fullScreenButton=control("⛶ 全画面");
        fullScreenButton.setOnClickListener(v->{
            displayMode.toggle();
            updateDisplayMode();
        });
        LinearLayout.LayoutParams fullParams=new LinearLayout.LayoutParams(0,dp(46),1);
        fullParams.setMargins(0,0,dp(8),0);
        actions.addView(fullScreenButton,fullParams);
        // Exit remains accessible in the revealed overlay and normal layout.
        Button exit=control("← 一覧へ");
        exit.setContentDescription("プレイヤーを終了して動画一覧へ戻る");
        exit.setOnClickListener(v->finish());
        LinearLayout.LayoutParams exitParams=new LinearLayout.LayoutParams(0,dp(46),1);
        exitParams.setMargins(0,0,dp(8),0);
        actions.addView(exit,exitParams);
        zoomReset=control("1.0×");
        zoomReset.setContentDescription("動画の拡大をリセット");
        zoomReset.setOnClickListener(v->videoArea.resetZoom());
        actions.addView(zoomReset,new LinearLayout.LayoutParams(0,dp(46),1));
        for(Button b:new Button[]{playPause,fullScreenButton,exit,zoomReset}){
            b.setMinWidth(0);b.setMinimumWidth(0);
            b.setPadding(dp(2),0,dp(2),0);
            b.setMaxLines(1);
            b.setEllipsize(TextUtils.TruncateAt.END);
        }
        videoArea.setZoomListener(scale->{
            zoomReset.setText(String.format(java.util.Locale.US,"%.1f×",scale));
            zoomReset.setContentDescription(String.format(java.util.Locale.JAPAN,
                "拡大率 %.1f 倍。タップして等倍に戻す",scale));
        });
        controls.addView(actions,new LinearLayout.LayoutParams(-1,dp(48)));
        root.addView(controls,new FrameLayout.LayoutParams(-1,dp(124),Gravity.BOTTOM));
        header.setClickable(true);
        controls.setClickable(true);

        setContentView(root);
        SafeWindowLayout.apply(this,root,true);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            playerInsets=insets;
            layoutPlayer();
            return insets;
        });
        updateDisplayMode();
        videoArea.setGestureListener(()->{
            if(displayMode.fullscreen())showOverlay();
        });
        videoArea.setOnClickListener(v->{
            if(displayMode.fullscreen()){
                if(PlayerOverlayPolicy.visibleAfterTap(overlayVisible))showOverlay();
                else{
                    ticker.removeCallbacks(hideOverlay);
                    setOverlayVisible(false);
                }
                return;
            }
            if(!prepared)return;
            if(video.isPlaying()){video.pause();resumeAfterPause=false;}
            else{video.start();resumeAfterPause=true;}
            updatePlayButton();
        });
        video.setOnPreparedListener(mp->{
            prepared=true;
            int duration=Math.max(0,video.getDuration());
            seek.setMax(Math.max(1,duration));
            totalTime.setText(formatTime(duration));
            if(pendingPosition>0)video.seekTo(Math.min(pendingPosition,duration));
            video.start();resumeAfterPause=true;
            updatePlayButton();
            showOverlay();
        });
        video.setOnCompletionListener(mp->{
            resumeAfterPause=false;
            updatePlayButton();
            showOverlay();
        });
        video.setOnErrorListener((mp,what,extra)->{
            prepared=false;
            showOverlay();
            new AlertDialog.Builder(this)
                .setTitle("再生できませんでした")
                .setMessage("動画形式・コーデックが端末に対応していない可能性があります。外部プレイヤーでも開けます。")
                .setPositiveButton("外部で再生",(d,w)->openExternally())
                .setNegativeButton("戻る",(d,w)->finish())
                .show();
            return true;
        });
        video.setVideoURI(mediaUri);
    }
    private void updatePlayButton(){
        if(playPause!=null)playPause.setText(
                video!=null&&prepared&&video.isPlaying()?"Ⅱ 一時停止":"▶ 再生");
    }
    private boolean isLandscape(){
        return getResources().getConfiguration().orientation==
                Configuration.ORIENTATION_LANDSCAPE;
    }
    private void setMargins(View view,int l,int t,int r,int b){
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)view.getLayoutParams();
        if(lp.leftMargin==l&&lp.topMargin==t&&lp.rightMargin==r&&lp.bottomMargin==b)return;
        lp.setMargins(l,t,r,b);
        view.setLayoutParams(lp);
    }
    private void layoutPlayer(){
        if(root==null||displayMode==null)return;
        boolean fullscreen=displayMode.fullscreen();
        int l=0,t=0,r=0,b=0,sl=0,st=0,sr=0,sb=0;
        if(playerInsets!=null){
            if(Build.VERSION.SDK_INT>=30){
                int types=WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout();
                Insets visible=playerInsets.getInsets(types);
                Insets stable=playerInsets.getInsetsIgnoringVisibility(types);
                l=visible.left;t=visible.top;r=visible.right;b=visible.bottom;
                sl=stable.left;st=stable.top;sr=stable.right;sb=stable.bottom;
            }else{
                l=playerInsets.getSystemWindowInsetLeft();t=playerInsets.getSystemWindowInsetTop();
                r=playerInsets.getSystemWindowInsetRight();b=playerInsets.getSystemWindowInsetBottom();
                sl=playerInsets.getStableInsetLeft();st=playerInsets.getStableInsetTop();
                sr=playerInsets.getStableInsetRight();sb=playerInsets.getStableInsetBottom();
                android.view.DisplayCutout cutout=playerInsets.getDisplayCutout();
                if(cutout!=null){
                    sl=Math.max(sl,cutout.getSafeInsetLeft());st=Math.max(st,cutout.getSafeInsetTop());
                    sr=Math.max(sr,cutout.getSafeInsetRight());sb=Math.max(sb,cutout.getSafeInsetBottom());
                    l=Math.max(l,cutout.getSafeInsetLeft());t=Math.max(t,cutout.getSafeInsetTop());
                    r=Math.max(r,cutout.getSafeInsetRight());b=Math.max(b,cutout.getSafeInsetBottom());
                }
            }
        }
        int pl=fullscreen?0:l,pt=fullscreen?0:t,pr=fullscreen?0:r,pb=fullscreen?0:b;
        if(root.getPaddingLeft()!=pl||root.getPaddingTop()!=pt||
                root.getPaddingRight()!=pr||root.getPaddingBottom()!=pb)
            root.setPadding(pl,pt,pr,pb);
        // Fullscreen always uses the entire viewport, independent of overlay visibility.
        setMargins(videoArea,0,PlayerOverlayPolicy.reserved(fullscreen,dp(58)),0,
                PlayerOverlayPolicy.reserved(fullscreen,dp(124)));
        setMargins(header,fullscreen?sl:0,fullscreen?st:0,fullscreen?sr:0,0);
        setMargins(controls,fullscreen?sl:0,0,fullscreen?sr:0,fullscreen?sb:0);
    }
    private void setOverlayVisible(boolean visible){
        overlayVisible=visible;
        if(header!=null)header.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
        if(controls!=null)controls.setVisibility(visible?View.VISIBLE:View.INVISIBLE);
    }
    private void scheduleOverlayHide(){
        ticker.removeCallbacks(hideOverlay);
        if(overlayVisible&&PlayerOverlayPolicy.canHide(displayMode!=null&&displayMode.fullscreen(),
                prepared&&video!=null&&video.isPlaying(),touching||dragging))
            ticker.postDelayed(hideOverlay,PlayerOverlayPolicy.HIDE_DELAY_MS);
    }
    private void showOverlay(){
        setOverlayVisible(true);
        scheduleOverlayHide();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            touching=true;
            ticker.removeCallbacks(hideOverlay);
        }
        boolean handled=super.dispatchTouchEvent(event);
        // Do not reveal on ACTION_UP: a video tap may have just hidden the
        // overlay. Real zoom/pan gestures reveal via the viewport listener.
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
            touching=false;
            if(displayMode!=null&&displayMode.fullscreen()&&!isFinishing())
                scheduleOverlayHide();
        }
        return handled;
    }
    private void updateDisplayMode(){
        if(displayMode==null||root==null)return;
        displayMode.orientationChanged(isLandscape());
        boolean fullscreen=displayMode.fullscreen();
        header.setBackgroundColor(fullscreen?0xB3000000:ShareSaveTheme.CARD);
        controls.setBackgroundColor(fullscreen?0xB3000000:ShareSaveTheme.SUB_BG);
        if(fullScreenButton!=null)fullScreenButton.setText(fullscreen?"全画面解除":"⛶ 全画面");
        SafeWindowLayout.immersive(this,fullscreen,true);
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController controller=getWindow().getInsetsController();
            if(controller!=null){
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if(fullscreen)controller.hide(WindowInsets.Type.systemBars());
                else controller.show(WindowInsets.Type.systemBars());
            }
        }
        layoutPlayer();
        root.requestApplyInsets();
        showOverlay();
    }
    @Override public void onConfigurationChanged(Configuration configuration){
        super.onConfigurationChanged(configuration);
        updateDisplayMode();
    }
    @Override public void onBackPressed(){
        if(displayMode.fullscreen()){
            displayMode.leaveFullscreen();
            updateDisplayMode();
        }else finish();
    }
    private void openExternally(){
        try{
            Intent intent=new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(mediaUri,"video/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent,"再生アプリを選択"));
        }catch(Exception e){
            new AlertDialog.Builder(this).setMessage("動画を開けるアプリが見つかりません。")
                .setPositiveButton("OK",null).show();
        }
    }
    @Override protected void onResume(){
        super.onResume();
        ticker.removeCallbacks(updateProgress);
        ticker.post(updateProgress);
        updateDisplayMode();
        if(prepared&&resumeAfterPause)video.start();
        scheduleOverlayHide();
    }
    @Override protected void onPause(){
        ticker.removeCallbacks(updateProgress);
        ticker.removeCallbacks(hideOverlay);
        touching=false;
        dragging=false;
        if(video!=null&&prepared){
            pendingPosition=video.getCurrentPosition();
            resumeAfterPause=video.isPlaying();
            video.pause();
        }
        super.onPause();
    }
    @Override public void onSaveInstanceState(Bundle state){
        state.putInt("play_position",video!=null&&prepared?
            video.getCurrentPosition():pendingPosition);
        state.putBoolean("display_landscape",isLandscape());
        state.putInt("display_override",displayMode.overrideValue());
        state.putFloat("video_zoom",videoArea.zoomScale());
        state.putFloat("video_center_x",videoArea.zoomCenterX());
        state.putFloat("video_center_y",videoArea.zoomCenterY());
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy(){
        ticker.removeCallbacks(updateProgress);
        ticker.removeCallbacks(hideOverlay);
        if(video!=null)video.stopPlayback();
        super.onDestroy();
    }
}
