package jp.sharesave.android;
import java.util.Locale;
import java.util.TreeMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Counts observable engine messages only, never sends requests or stores URLs. */
final class TransferTelemetry {
    private static final Pattern HTTP=Pattern.compile("\\bHTTP(?:/[0-9.]+)?(?:\\s+(?:error|status|code))?\\s*[:=]?\\s+([45][0-9]{2})\\b",Pattern.CASE_INSENSITIVE);
    private final TreeMap<Integer,Integer> http=new TreeMap<>();
    private int lastHttp,retryLines,timeoutLines;
    private long lastOutputAt;
    static final class Snapshot {
        final String httpCounts;final int lastHttp,retryLines,timeoutLines;final long lastOutputAt;
        Snapshot(String h,int l,int r,int t,long at){httpCounts=h;lastHttp=l;retryLines=r;timeoutLines=t;lastOutputAt=at;}
    }
    synchronized void reset(){http.clear();lastHttp=retryLines=timeoutLines=0;lastOutputAt=0;}
    synchronized boolean accept(String line,long now){
        if(line==null||line.trim().isEmpty())return false;
        lastOutputAt=now;
        // Inspect redacted text so numbers in URLs and authorization data are not counted.
        String safe=DownloadErrorText.scrub(line);
        Matcher m=HTTP.matcher(safe);
        boolean changed=false;
        if(m.find()){
            int code=Integer.parseInt(m.group(1));lastHttp=code;
            int old=http.containsKey(code)?http.get(code):0;
            http.put(code,Math.min(Integer.MAX_VALUE-1,old+1));changed=true;
        }
        String lower=safe.toLowerCase(Locale.ROOT);
        if(lower.contains("retrying")||lower.contains("retry attempt")||lower.contains("retry in")){
            if(retryLines<Integer.MAX_VALUE)retryLines++;changed=true;
        }
        if(lower.contains("timed out")||lower.contains("timeout")||lower.contains("タイムアウト")){
            if(timeoutLines<Integer.MAX_VALUE)timeoutLines++;changed=true;
        }
        return changed;
    }
    synchronized Snapshot snapshot(){
        StringBuilder s=new StringBuilder();
        for(Map.Entry<Integer,Integer> entry:http.entrySet()){
            if(s.length()>0)s.append(" / ");
            s.append(entry.getKey()).append(": ").append(entry.getValue()).append("行");
        }
        return new Snapshot(s.toString(),lastHttp,retryLines,timeoutLines,lastOutputAt);
    }
    static String age(long at,long now){
        return at<=0?"未観測":Math.max(0,(now-at)/1000)+"秒前";
    }
}
