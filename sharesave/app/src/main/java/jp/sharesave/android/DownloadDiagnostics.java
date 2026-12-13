package jp.sharesave.android;
import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
/** Bounded private history, independent from the current-job state. */
final class DownloadDiagnostics {
    private DownloadDiagnostics(){}
    private static SharedPreferences prefs(Context c){
        return c.getSharedPreferences("sharesave_failure_history",Context.MODE_PRIVATE);
    }
    static synchronized void begin(Context c){
        recoverInterrupted(c);
        prefs(c).edit().putBoolean("running",true).commit();
    }
    static synchronized void complete(Context c){
        prefs(c).edit().putBoolean("running",false).commit();
    }
    static synchronized void recoverInterrupted(Context c){
        if(prefs(c).getBoolean("running",false))
            failure(c,"処理が中断されました","アプリまたはOSによる停止の可能性","");
    }
    static synchronized void failure(Context c,String category,String message,String summary){
        SharedPreferences p=prefs(c);
        if(!p.getBoolean("running",false))return;
        SharedPreferences state=DownloadService.state(c);
        long started=state.getLong("debug_started_at",0);
        long seconds=started>0?Math.max(0,(System.currentTimeMillis()-started)/1000):0;
        String entry=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",java.util.Locale.JAPAN)
            .format(new java.util.Date())+" / "+category+"\n"
            +"段階: "+state.getString("debug_stage","不明")+" / "+seconds+"秒\n"
            +"作業データ: "+state.getLong("debug_work_bytes",0)+" bytes"
            +" / 保存済み: "+state.getLong("debug_saved_bytes",0)+" bytes\n"
            +"作業領域空き: "+state.getLong("debug_work_free",-1)+" bytes"
            +" / 保存領域空き: "+PendingVideoStore.freeSpaceForMedia(c)+" bytes\n"
            +"HTTPエラー出力行: "+state.getString("debug_http_counts","未記録")+"\n"
            +"再試行関連出力: "+state.getInt("debug_retry_lines",0)+" 行\n"
            +"エンジン: "+state.getString("engine_core_version","不明")+"\n"
            +DownloadErrorText.scrub(message)+"\n"+DownloadErrorText.scrub(summary);
        if(entry.length()>4000)entry=entry.substring(0,4000);
        JSONArray old;
        try{old=new JSONArray(p.getString("history","[]"));}catch(Exception e){old=new JSONArray();}
        JSONArray next=new JSONArray();
        next.put(entry);
        for(int i=0;i<Math.min(29,old.length());i++)next.put(old.optString(i));
        p.edit().putString("history",next.toString()).putBoolean("running",false).commit();
    }
    static synchronized String report(Context c){
        StringBuilder out=new StringBuilder();
        try{
            JSONArray history=new JSONArray(prefs(c).getString("history","[]"));
            for(int i=0;i<history.length();i++)out.append(history.optString(i)).append("\n\n");
        }catch(Exception e){return "失敗履歴を読み込めませんでした。";}
        return out.length()==0?"記録された失敗履歴はありません。":out.toString();
    }
}
