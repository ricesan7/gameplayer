package jp.sharesave.android;

/** Geometry in viewport pixels, with a normalized video-space center. */
final class VideoZoomState {
    static final float MIN=1f, MAX=5f;
    private float scale=MIN,cx=0.5f,cy=0.5f;
    private float viewportWidth,viewportHeight,baseWidth,baseHeight;
    float scale(){return scale;}
    float centerX(){return cx;}
    float centerY(){return cy;}
    boolean ready(){return viewportWidth>0&&viewportHeight>0&&baseWidth>0&&baseHeight>0;}
    void resize(float vw,float vh,float bw,float bh){
        viewportWidth=vw;viewportHeight=vh;baseWidth=bw;baseHeight=bh;
        constrain();
    }
    void restore(float scale,float x,float y){
        this.scale=Float.isFinite(scale)?clamp(scale,MIN,MAX):MIN;
        cx=Float.isFinite(x)?clamp(x,0f,1f):0.5f;
        cy=Float.isFinite(y)?clamp(y,0f,1f):0.5f;
        constrain();
    }
    void reset(){scale=MIN;cx=cy=0.5f;}
    void gesture(float factor,float oldX,float oldY,float newX,float newY){
        if(!ready()||!Float.isFinite(factor)||factor<=0||
            !Float.isFinite(oldX)||!Float.isFinite(oldY)||
            !Float.isFinite(newX)||!Float.isFinite(newY))return;
        float next=clamp(scale*factor,MIN,MAX);
        // Keep the video pixel under the old finger centroid at the new centroid.
        cx+=(oldX-viewportWidth/2)/(baseWidth*scale)
             -(newX-viewportWidth/2)/(baseWidth*next);
        cy+=(oldY-viewportHeight/2)/(baseHeight*scale)
             -(newY-viewportHeight/2)/(baseHeight*next);
        scale=next;
        constrain();
    }
    float translationX(){return ready()?(0.5f-cx)*baseWidth*scale:0f;}
    float translationY(){return ready()?(0.5f-cy)*baseHeight*scale:0f;}
    private void constrain(){
        if(scale<=MIN){reset();return;}
        if(!ready())return;
        cx=axis(cx,viewportWidth,baseWidth*scale);
        cy=axis(cy,viewportHeight,baseHeight*scale);
    }
    private static float axis(float center,float viewport,float scaled){
        if(scaled<=viewport)return 0.5f;
        float half=viewport/(2*scaled);
        return clamp(center,half,1f-half);
    }
    private static float clamp(float x,float min,float max){
        return Math.max(min,Math.min(max,x));
    }
}
