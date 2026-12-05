package jp.sharesave.android;

/** Fullscreen geometry never depends on the temporary visibility of controls. */
final class PlayerOverlayPolicy {
    static final long HIDE_DELAY_MS=3500L;
    private PlayerOverlayPolicy(){}
    static boolean visibleAfterTap(boolean visible){return !visible;}
    static int reserved(boolean fullscreen,int normalSize){
        return fullscreen?0:normalSize;
    }
    static boolean canHide(boolean fullscreen,boolean playing,boolean interacting){
        return fullscreen&&playing&&!interacting;
    }
}
