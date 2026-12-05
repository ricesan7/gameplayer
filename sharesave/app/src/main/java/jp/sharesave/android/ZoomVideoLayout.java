package jp.sharesave.android;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.VideoView;

/**
 * Gesture viewport for the existing VideoView. Keep the decoder, controls and
 * touch coordinates independent of the child's visual transformation.
 */
final class ZoomVideoLayout extends FrameLayout {
    interface ZoomListener {void changed(float scale);}
    private final VideoView video;
    private final VideoZoomState zoom=new VideoZoomState();
    private final int slop;
    private ZoomListener listener;
    private Runnable gestureListener;
    void setGestureListener(Runnable listener){gestureListener=listener;}
    private void notifyGesture(){if(gestureListener!=null)gestureListener.run();}
    private int firstId=-1,secondId=-1;
    private float lastX,lastY,lastSpan,downX,downY;
    private boolean moved,multi;
    ZoomVideoLayout(Context c,VideoView video){
        super(c);
        this.video=video;
        slop=ViewConfiguration.get(c).getScaledTouchSlop();
        setBackgroundColor(Color.BLACK);
        setClipChildren(true);
        setClipToPadding(true);
        setClickable(true);
        setContentDescription("動画。ピンチで拡大・縮小、拡大中はドラッグで移動、タップで操作パネル切替（通常表示では再生・停止）");
        addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
    }
    void setZoomListener(ZoomListener listener){
        this.listener=listener;
        if(listener!=null)listener.changed(zoom.scale());
    }
    float zoomScale(){return zoom.scale();}
    float zoomCenterX(){return zoom.centerX();}
    float zoomCenterY(){return zoom.centerY();}
    void restoreZoom(float scale,float x,float y){zoom.restore(scale,x,y);applyZoom();}
    void resetZoom(){zoom.reset();applyZoom();}
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        super.onLayout(changed,l,t,r,b);
        zoom.resize(getWidth(),getHeight(),video.getWidth(),video.getHeight());
        applyZoom();
    }
    private void applyZoom(){
        video.setPivotX(video.getWidth()/2f);
        video.setPivotY(video.getHeight()/2f);
        video.setScaleX(zoom.scale());
        video.setScaleY(zoom.scale());
        // FrameLayout centers the unscaled child. Correct for pixel rounding.
        video.setTranslationX(zoom.translationX()+getWidth()/2f-video.getLeft()-video.getWidth()/2f);
        video.setTranslationY(zoom.translationY()+getHeight()/2f-video.getTop()-video.getHeight()/2f);
        if(listener!=null)listener.changed(zoom.scale());
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent e){return true;}
    private void seed(MotionEvent e,int excluded){
        firstId=secondId=-1;
        int a=-1,b=-1;
        for(int i=0;i<e.getPointerCount();i++){
            if(i==excluded)continue;
            if(a<0)a=i;
            else if(b<0){b=i;break;}
        }
        if(a<0)return;
        firstId=e.getPointerId(a);
        lastX=e.getX(a);lastY=e.getY(a);lastSpan=0f;
        if(b>=0){
            secondId=e.getPointerId(b);
            lastX=(lastX+e.getX(b))/2f;lastY=(lastY+e.getY(b))/2f;
            lastSpan=span(e,a,b);
        }
    }
    private static float span(MotionEvent e,int a,int b){
        return (float)Math.hypot(e.getX(a)-e.getX(b),e.getY(a)-e.getY(b));
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                moved=multi=false;seed(e,-1);downX=lastX;downY=lastY;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                multi=true;moved=true;seed(e,-1);notifyGesture();return true;
            case MotionEvent.ACTION_POINTER_UP:
                seed(e,e.getActionIndex());return true;
            case MotionEvent.ACTION_MOVE:
                int a=e.findPointerIndex(firstId);
                int b=e.findPointerIndex(secondId);
                if(a<0||(secondId!=-1&&b<0)){seed(e,-1);return true;}
                float x=e.getX(a),y=e.getY(a);
                if(b>=0){
                    float nextSpan=span(e,a,b);
                    x=(x+e.getX(b))/2f;y=(y+e.getY(b))/2f;
                    if(lastSpan>=1f&&nextSpan>=1f){
                        zoom.gesture(nextSpan/lastSpan,lastX,lastY,x,y);
                        applyZoom();
                    }
                    lastSpan=nextSpan;
                }else{
                    if(!moved&&Math.hypot(x-downX,y-downY)>slop){
                        moved=true;
                        notifyGesture();
                    }
                    if(moved&&zoom.scale()>1f){
                        zoom.gesture(1f,lastX,lastY,x,y);
                        applyZoom();
                    }
                }
                lastX=x;lastY=y;return true;
            case MotionEvent.ACTION_UP:
                if(!multi&&!moved)performClick();
                firstId=secondId=-1;
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                firstId=secondId=-1;
                getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            default:return true;
        }
    }
    @Override public boolean performClick(){return super.performClick();}
}
