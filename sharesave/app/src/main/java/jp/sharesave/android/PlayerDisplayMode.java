package jp.sharesave.android;

/** Rotation is the default, not an unconditionally forced fullscreen mode. */
final class PlayerDisplayMode {
    private static final int AUTO=0, NORMAL=1, FULL=2;
    private boolean landscape;
    private int override=AUTO;
    PlayerDisplayMode(boolean landscape){this.landscape=landscape;}
    boolean fullscreen(){return override==FULL||(override==AUTO&&landscape);}
    void toggle(){override=fullscreen()?NORMAL:FULL;}
    void leaveFullscreen(){override=NORMAL;}
    void orientationChanged(boolean next){
        if(next!=landscape){
            landscape=next;
            override=AUTO;
        }
    }
    int overrideValue(){return override;}
    void restoreOverride(int value){override=value==NORMAL||value==FULL?value:AUTO;}
}
