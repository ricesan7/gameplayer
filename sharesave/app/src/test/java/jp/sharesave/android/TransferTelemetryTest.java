package jp.sharesave.android;
import org.junit.Test;
import static org.junit.Assert.*;
public class TransferTelemetryTest {
    @Test public void countsObservedHttpLinesNotSuccessfulProbe(){
        TransferTelemetry t=new TransferTelemetry();
        t.accept("HTTP 200",100);
        t.accept("[https @ ptr] HTTP error 404 Not Found",200);
        t.accept("ERROR: HTTP Error 404: Not Found",300);
        t.accept("HTTP/1.1 503 Service Unavailable",400);
        TransferTelemetry.Snapshot s=t.snapshot();
        assertEquals("404: 2行 / 503: 1行",s.httpCounts);
        assertEquals(503,s.lastHttp);
        assertEquals(400,s.lastOutputAt);
    }
    @Test public void redactAndReset(){
        TransferTelemetry t=new TransferTelemetry();
        t.accept("https://example.org/HTTP%20404?token=secret",10);
        t.accept("Authorization: HTTP error 403",20);
        assertEquals("",t.snapshot().httpCounts);
        t.accept("Retrying in 3 seconds",30);
        t.accept("Connection timed out",40);
        assertEquals(1,t.snapshot().retryLines);
        assertEquals(1,t.snapshot().timeoutLines);
        t.reset();
        assertEquals(0,t.snapshot().lastHttp);
        assertEquals(0,t.snapshot().retryLines);
        assertEquals(0,t.snapshot().lastOutputAt);
    }
    @Test public void elapsedClamps(){
        assertEquals("未観測",TransferTelemetry.age(0,1000));
        assertEquals("4秒前",TransferTelemetry.age(1000,5000));
        assertEquals("0秒前",TransferTelemetry.age(6000,5000));
    }
}
