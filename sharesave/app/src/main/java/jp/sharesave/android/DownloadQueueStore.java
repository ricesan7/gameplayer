package jp.sharesave.android;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * One-at-a-time persistent download queue. Jobs are kept in app-private
 * SharedPreferences (excluded from Android backup); cookies are NOT persisted.
 * Signed media URLs can expire while waiting, so failures are never retried
 * automatically. Terminal history retains only a sanitized display label.
 *
 * All mutations are serialized and synchronously committed before a download
 * can start, avoiding duplicate/lost jobs during activity recreation.
 */
final class DownloadQueueStore {
    static final String QUEUED="queued",RUNNING="running",DONE="done",
        FAILED="failed",CANCELLED="cancelled",INTERRUPTED="interrupted";
    static final int MAX_PENDING=20;
    private static final int MAX_HISTORY=12;
    private static final String FILE="sharesave_queue_v1", KEY="items";
    private DownloadQueueStore(){}

    static final class Item {
        final String id,url,referer,origin,agent,label,status,details;
        final long created;
        Item(String id,String url,String referer,String origin,String agent,
             String label,String status,String details,long created){
            this.id=id;this.url=url;this.referer=referer;this.origin=origin;
            this.agent=agent;this.label=label;this.status=status;
            this.details=details;this.created=created;
        }
        Item withStatus(String status,String details,boolean eraseUrl){
            return new Item(id,eraseUrl?"":url,eraseUrl?"":referer,
                eraseUrl?"":origin,eraseUrl?"":agent,label,status,details,created);
        }
        boolean pending(){return QUEUED.equals(status);}
        boolean active(){return RUNNING.equals(status);}
        boolean terminal(){return !pending()&&!active();}
        JSONObject json(){
            JSONObject x=new JSONObject();
            try{
                x.put("id",id);x.put("url",url);x.put("referer",referer);
                x.put("origin",origin);x.put("agent",agent);x.put("label",label);
                x.put("status",status);x.put("details",details);
                x.put("created",created);
            }catch(Exception e){throw new IllegalStateException(e);}
            return x;
        }
        static Item parse(JSONObject x){
            return new Item(x.optString("id",""),x.optString("url",""),
                x.optString("referer",""),x.optString("origin",""),
                x.optString("agent",""),x.optString("label","動画"),
                x.optString("status",""),x.optString("details",""),
                x.optLong("created",0));
        }
    }
    static final class EnqueueResult {
        final boolean added;
        final String message;
        final String id;
        final int pendingCount;
        EnqueueResult(boolean added,String message,String id,int pendingCount){
            this.added=added;this.message=message;this.id=id;
            this.pendingCount=pendingCount;
        }
    }
    private static SharedPreferences prefs(Context c){
        return c.getSharedPreferences(FILE,Context.MODE_PRIVATE);
    }
    private static ArrayList<Item> read(Context c){
        ArrayList<Item> items=new ArrayList<>();
        String raw=prefs(c).getString(KEY,"[]");
        try{
            JSONArray array=new JSONArray(raw);
            for(int i=0;i<array.length();i++){
                JSONObject o=array.optJSONObject(i);
                if(o==null)continue;
                Item item=Item.parse(o);
                if(!item.id.isEmpty())items.add(item);
            }
        }catch(Exception e){
            throw new IllegalStateException("ダウンロード予約一覧を読み込めません",e);
        }
        return items;
    }
    private static void write(Context c,List<Item> items){
        JSONArray array=new JSONArray();
        for(Item item:items)array.put(item.json());
        if(!prefs(c).edit().putString(KEY,array.toString()).commit())
            throw new IllegalStateException("ダウンロード予約を端末へ保存できません");
    }
    private static int count(List<Item> list,boolean includingActive){
        int total=0;
        for(Item i:list)if(i.pending()||(includingActive&&i.active()))total++;
        return total;
    }
    private static ArrayList<String> statuses(List<Item> list){
        ArrayList<String> states=new ArrayList<>();
        for(Item item:list)states.add(item.status);
        return states;
    }
    private static String safeValue(String s,int limit){
        return s==null?"":s.length()>limit?s.substring(0,limit):s;
    }
    private static String labelFor(String url){
        try{
            URI u=new URI(url);
            String host=u.getHost();
            String path=u.getPath();
            if(host==null)return "動画";
            String tail=path==null?"":path.substring(path.lastIndexOf('/')+1);
            if(tail.length()>30)tail=tail.substring(0,27)+"…";
            // Query tokens and fragments are never displayed or retained in history.
            return host+(tail.isEmpty()?"":" / "+tail);
        }catch(Exception e){return "動画";}
    }
    static synchronized EnqueueResult enqueue(Context c,Intent request){
        String url=request.getStringExtra(DownloadService.EXTRA_URL);
        if(!StreamDetails.safe(url))
            return new EnqueueResult(false,"HTTPSの動画URLが必要です","",0);
        ArrayList<Item> list=read(c);
        int pending=count(list,true);
        if(pending>=MAX_PENDING)
            return new EnqueueResult(false,"予約上限（"+MAX_PENDING+"件）に達しました","",pending);
        for(Item item:list){
            if((item.pending()||item.active())&&url.equals(item.url))
                return new EnqueueResult(false,"この動画はすでに予約済みです",item.id,pending);
        }
        String id=UUID.randomUUID().toString();
        Item next=new Item(id,url,
            safeValue(request.getStringExtra(DownloadService.EXTRA_REFERER),8192),
            safeValue(request.getStringExtra(DownloadService.EXTRA_ORIGIN),1024),
            safeValue(request.getStringExtra(DownloadService.EXTRA_UA),512),
            labelFor(url),QUEUED,"",System.currentTimeMillis());
        list.add(next);
        write(c,list);
        return new EnqueueResult(true,"予約に追加しました",id,pending+1);
    }
    static synchronized List<Item> snapshot(Context c){
        return Collections.unmodifiableList(new ArrayList<>(read(c)));
    }
    static synchronized boolean hasPending(Context c){
        return count(read(c),false)>0;
    }
    static synchronized Item takeNext(Context c){
        ArrayList<Item> list=read(c);
        int pos=DownloadQueueOrder.firstQueued(statuses(list));
        if(pos<0)return null;
        Item item=list.get(pos);
        Item running=item.withStatus(RUNNING,"",false);
        list.set(pos,running);
        write(c,list);
        return running;
    }
    static synchronized void finish(Context c,String id,String status,String details){
        ArrayList<Item> list=read(c);
        for(int i=0;i<list.size();i++){
            Item item=list.get(i);
            if(!item.id.equals(id))continue;
            if(!item.active())return;
            String safe=DownloadErrorText.scrub(safeValue(details,220));
            list.set(i,item.withStatus(status,safe,true));
            trimHistory(list);
            write(c,list);
            return;
        }
    }
    private static void trimHistory(ArrayList<Item> list){
        int history=0;
        for(int i=list.size()-1;i>=0;i--){
            if(list.get(i).terminal())history++;
            if(history>MAX_HISTORY)list.remove(i);
        }
    }
    /** System killed the active service; do not silently download again. */
    static synchronized void markInterrupted(Context c){
        ArrayList<Item> list=read(c);
        boolean changed=false;
        for(int i=0;i<list.size();i++)if(list.get(i).active()){
            list.set(i,list.get(i).withStatus(INTERRUPTED,
                "アプリの処理が中断されました。配信ページを確認して再予約してください。",true));
            changed=true;
        }
        if(changed){trimHistory(list);write(c,list);}
    }
    static synchronized boolean removePending(Context c,String id){
        ArrayList<Item> list=read(c);
        for(int i=0;i<list.size();i++)if(list.get(i).id.equals(id)&&list.get(i).pending()){
            list.remove(i);write(c,list);return true;
        }
        return false;
    }
    static synchronized boolean moveUp(Context c,String id){
        ArrayList<Item> list=read(c);
        for(int i=0;i<list.size();i++){
            if(!list.get(i).id.equals(id))continue;
            int prev=DownloadQueueOrder.previousQueued(statuses(list),i);
            if(prev<0)return false;
            Collections.swap(list,prev,i);
            write(c,list);
            return true;
        }
        return false;
    }
    static synchronized void clearHistory(Context c){
        ArrayList<Item> list=read(c);
        list.removeIf(Item::terminal);
        write(c,list);
    }
}
