package jp.sharesave.android;

import java.net.URI;

/**
 * Browser navigation policy: permit normal navigation on the same host,
 * ask before leaving the host following a real user tap, and keep blocking
 * unsolicited redirects and unsafe links while page-lock is enabled.
 */
final class BrowserNavigationPolicy {
    enum Decision { OPEN, CONFIRM, BLOCK }
    private BrowserNavigationPolicy(){}
    static boolean sameHost(String a,String b){
        if(!BrowserUrlRules.valid(a)||!BrowserUrlRules.valid(b))return false;
        try{
            String left=new URI(a).getHost();
            String right=new URI(b).getHost();
            return left!=null&&left.equalsIgnoreCase(right);
        }catch(Exception ignored){return false;}
    }
    static Decision decide(String current,String target,boolean locked,
                           boolean hasGesture,boolean redirect){
        if(!BrowserUrlRules.valid(target))return Decision.BLOCK;
        if(!locked||current==null||sameHost(current,target))
            return Decision.OPEN;
        return hasGesture&&!redirect?Decision.CONFIRM:Decision.BLOCK;
    }
}
