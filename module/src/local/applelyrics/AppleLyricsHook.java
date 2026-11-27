package local.applelyrics;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class AppleLyricsHook implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    private static final String KEY = "android.honor.media.metadata.LYRICS_WHOLE";
    private static String modulePath;
    private static ClassLoader appLoader;
    private static Class<?> continuationClass;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final Map<String,String> lyrics = new ConcurrentHashMap<String,String>();
    private static final Set<String> requested = Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
    private static volatile Object session, latestMetadata;
    private static volatile String currentId = "";
    private static final java.util.concurrent.atomic.AtomicLong stateRefresh = new java.util.concurrent.atomic.AtomicLong();
    private static final ThreadLocal<Boolean> publishing = new ThreadLocal<Boolean>();
    public void initZygote(StartupParam p) { modulePath = p.modulePath; }
    private static void log(String s) { Log.w("AppleHonorLyrics",s); XposedBridge.log("AppleHonorLyrics: "+s); }

    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) throws Throwable {
        if ("com.kugou.android.lite".equals(p.packageName)) {KugouLyricsHook.install(p);return;}
        if (!"com.apple.android.music".equals(p.packageName)) return;
        appLoader = p.classLoader;
        log("v0.2.5 loaded in "+p.processName);
        Class<?> metadata = XposedHelpers.findClass("android.media.MediaMetadata",null);
        XposedHelpers.findAndHookMethod("android.media.session.MediaSession",null,"setMetadata",metadata,new XC_MethodHook() {
            protected void beforeHookedMethod(MethodHookParam p) {
                if (Boolean.TRUE.equals(publishing.get())) return;
                if (p.args[0]==null) {currentId="";latestMetadata=null;return;}
                try {
                    session=p.thisObject; latestMetadata=p.args[0];
                    String id = string(p.args[0],"android.media.metadata.MEDIA_ID");
                    if (!id.equals(currentId)) {
                        currentId=id;
                        log("Metadata id="+id);
                    }
                    String lrc=lyrics.get(id);
                    if(lrc!=null) p.args[0]=augment(p.args[0],lrc);
                    else if(id.matches("[0-9]{6,15}") && requested.add(id)) fetch(id);
                } catch(Throwable t) {log("Metadata error "+t);}
            }
            protected void afterHookedMethod(MethodHookParam p) {
                if(p.hasThrowable() || p.args[0]==null)return;
                try {
                    if(!string(p.args[0],KEY).isEmpty())refreshPlaybackState(p.thisObject,p.args[0]);
                }catch(Throwable t){log("State refresh scheduling error "+t);}
            }
        });
        // This also captures lyrics loaded normally by Apple's own player.
        try {
            XposedHelpers.findAndHookMethod("com.apple.android.music.ttml.f",appLoader,"e",long.class,String[].class,long.class,String[].class,XposedHelpers.findClass("gi.c",appLoader),new XC_MethodHook() {
                protected void afterHookedMethod(MethodHookParam p) {
                    Object r=p.getResult();
                    if(r!=null && r.getClass().getName().equals("kotlin.Pair")) {
                        try {onResponse(String.valueOf(p.args[0]),XposedHelpers.callMethod(r,"component2"),true);} catch(Throwable t){log("Capture error "+t);}
                    }
                }
            });
        } catch(Throwable t) {log("Optional capture unavailable "+t);}
    }
    private static String string(Object m,String key) { Object s=XposedHelpers.callMethod(m,"getString",key);return s==null?"":s.toString(); }
    static void refreshPlaybackState(final Object target,Object metadata) throws Throwable {
        final String id=string(metadata,"android.media.metadata.MEDIA_ID");
        final long generation=stateRefresh.incrementAndGet();
        // Honor clears the lyric view's playback state on a song change. The
        // lyric metadata can arrive after Apple's last state notification.
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){public void run(){
            if(generation!=stateRefresh.get())return;
            try {
                Object controller=XposedHelpers.callMethod(target,"getController");
                Object current=XposedHelpers.callMethod(controller,"getMetadata");
                if(current==null || !id.equals(string(current,"android.media.metadata.MEDIA_ID")))return;
                Object state=XposedHelpers.callMethod(controller,"getPlaybackState");
                if(state==null)return;
                // Preserve the original position, speed, timestamp, and actions.
                XposedHelpers.callMethod(target,"setPlaybackState",state);
                log("Refreshed playback state id="+id+" state="+XposedHelpers.callMethod(state,"getState")+
                    " position="+XposedHelpers.callMethod(state,"getPosition"));
            }catch(Throwable t){log("State refresh error "+t);}
        }},200);
    }
    static Object augment(Object m,String lrc) throws Throwable {
        Class<?> builder=XposedHelpers.findClass("android.media.MediaMetadata$Builder",null);
        Object b=XposedHelpers.newInstance(builder,m);
        StringWriter json=new StringWriter();android.util.JsonWriter writer=new android.util.JsonWriter(json);
        writer.beginObject().name("type").value(2).name("lyric").value(lrc).endObject();writer.close();
        XposedHelpers.callMethod(b,"putString",KEY,json.toString());
        return XposedHelpers.callMethod(b,"build");
    }
    private static void fetch(final String id) {
        worker.execute(new Runnable(){public void run(){
            try {
                String cached=readCache(id);
                if(cached!=null){storeAndPublish(id,cached);log("Disk cache hit id="+id);return;}
                if(continuationClass==null) {
                    ZipFile zip=new ZipFile(modulePath); InputStream in=zip.getInputStream(zip.getEntry("assets/continuation.dex"));
                    ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))>0)out.write(buf,0,n);in.close();zip.close();
                    Class<?> loader=Class.forName("dalvik.system.InMemoryDexClassLoader");
                    ClassLoader cl=(ClassLoader)loader.getConstructor(ByteBuffer.class,ClassLoader.class).newInstance(ByteBuffer.wrap(out.toByteArray()),appLoader);
                    continuationClass=cl.loadClass("local.applelyrics.bridge.LyricsContinuation");
                }
                Class<?> iface=appLoader.loadClass("kotlin.coroutines.Continuation");
                final Object context=XposedHelpers.getStaticObjectField(appLoader.loadClass("ei.f"),"a");
                Object parent=Proxy.newProxyInstance(appLoader,new Class<?>[]{iface},new InvocationHandler(){public Object invoke(Object proxy,Method method,Object[] args){
                    if(method.getName().equals("getContext"))return context;
                    if(method.getName().equals("toString"))return "HonorLyricsCompletion";
                    return null;
                }});
                Object continuation=continuationClass.getConstructor(iface,Consumer.class).newInstance(parent,new Consumer<Object>(){public void accept(Object r){onResponse(id,r,false);}});
                Object repository=XposedHelpers.callStaticMethod(appLoader.loadClass("E.a"),"h");
                log("Request lyrics id="+id);
                Object r=XposedHelpers.callMethod(repository,"D0",id,new String[]{Locale.getDefault().getLanguage()},new String[0],continuation);
                if(r!=null && !r.toString().equals("COROUTINE_SUSPENDED")) onResponse(id,r,false);
            }catch(Throwable t){log("Fetch error id="+id+" "+t); requested.remove(id);}
        }});
    }
    private static void onResponse(final String id,Object response,boolean entity) {
        try {
            Object data=entity?response:null;
            if(!entity && response!=null) {
                Object[] list=(Object[])XposedHelpers.callMethod(response,"getData");
                if(list!=null && list.length>0)data=list[0];
            }
            if(data==null){log("No lyric data id="+id);return;}
            Object attrs=XposedHelpers.callMethod(data,"getAttributes");
            String xml=(String)XposedHelpers.callMethod(attrs,"getTtmlLocalizations");
            String fallback=(String)XposedHelpers.callMethod(attrs,"getTtml");
            if(xml==null || xml.length()==0)xml=fallback;
            if(xml==null){log("No TTML id="+id);return;}
            String lrc=convert(xml);
            if(lrc.length()==0 && fallback!=null && !xml.equals(fallback))lrc=convert(fallback);
            if(lrc.length()==0){log("No timed lyrics id="+id+"; Apple may provide static text only");return;}
            writeCache(id,lrc);
            storeAndPublish(id,lrc);
        }catch(Throwable t){log("Response error id="+id+" "+t);}
    }
    private static File cacheFile(String id) {
        Object app=XposedHelpers.callStaticMethod(XposedHelpers.findClass("android.app.ActivityThread",null),"currentApplication");
        File dir=new File((File)XposedHelpers.callMethod(app,"getFilesDir"),"honor-lockscreen-lyrics");
        if(!dir.isDirectory())dir.mkdirs();
        return new File(dir,id+".lrc");
    }
    private static String readCache(String id) {
        try {
            File f=cacheFile(id);if(!f.isFile() || f.length()>1024*1024)return null;
            InputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream();
            try {byte[] b=new byte[8192];int n;while((n=in.read(b))>0)out.write(b,0,n);}finally{in.close();}
            String lrc=new String(out.toByteArray(),"UTF-8");return lrc.length()==0?null:lrc;
        }catch(Throwable t){return null;}
    }
    private static void writeCache(String id,String lrc) {
        try {
            File f=cacheFile(id),tmp=new File(f.getPath()+".tmp");
            OutputStream out=new FileOutputStream(tmp);try{out.write(lrc.getBytes("UTF-8"));}finally{out.close();}
            tmp.renameTo(f);
            File[] files=f.getParentFile().listFiles();
            if(files!=null && files.length>256){Arrays.sort(files,new Comparator<File>(){public int compare(File a,File b){return Long.compare(a.lastModified(),b.lastModified());}});for(int i=0;i<files.length-256;i++)files[i].delete();}
        }catch(Throwable t){log("Cache write failed "+t);}
    }
    private static void storeAndPublish(final String id,String lrc) {
            if(lyrics.size()>64)lyrics.clear();lyrics.put(id,lrc);
            log("Lyrics ready id="+id+" lines="+lrc.split("\n").length+" chars="+lrc.length());
            new Handler(Looper.getMainLooper()).post(new Runnable(){public void run(){
                if(!id.equals(currentId))return;
                try { publishing.set(true);XposedHelpers.callMethod(session,"setMetadata",augment(latestMetadata,lyrics.get(id)));log("Published lyrics id="+id);}
                catch(Throwable t){log("Publish error "+t);}finally{publishing.remove();}
            }});
    }
    public static String convert(String xml) throws Exception {
        DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
        if(xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY"))throw new IllegalArgumentException("Unsupported XML declaration");
        factory.setExpandEntityReferences(false);
        Document doc=factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        NodeList ps=doc.getElementsByTagNameNS("*","p");
        TreeMap<Long,String> lines=new TreeMap<Long,String>();
        for(int i=0;i<ps.getLength();i++){
            Element e=(Element)ps.item(i);String begin=e.getAttribute("begin");
            if(begin.length()==0)continue;
            long ms=time(begin);String text=text(e).trim().replaceAll("[\\r\\n\\t]+"," ");
            if(text.length()>0){String old=lines.get(ms);lines.put(ms,old==null?text:old+" "+text);}
        }
        StringBuilder out=new StringBuilder();
        for(Map.Entry<Long,String> e:lines.entrySet()) {long ms=e.getKey();out.append(String.format(Locale.US,"[%02d:%02d.%03d]%s\n",ms/60000,(ms/1000)%60,ms%1000,e.getValue()));}
        return out.toString();
    }
    private static String text(Node n){
        if(n.getNodeType()==Node.TEXT_NODE)return n.getNodeValue();
        if(n instanceof Element){Element e=(Element)n;String role=e.getAttributeNS("http://www.w3.org/ns/ttml#metadata","role");if(role.contains("translation")||role.contains("transliteration"))return "";}
        StringBuilder b=new StringBuilder();for(Node c=n.getFirstChild();c!=null;c=c.getNextSibling())b.append(text(c));return b.toString();
    }
    private static long time(String s){
        if(s.endsWith("ms"))return Math.round(Double.parseDouble(s.substring(0,s.length()-2)));
        if(s.endsWith("s"))return Math.round(Double.parseDouble(s.substring(0,s.length()-1))*1000);
        double t=0;for(String part:s.split(":"))t=t*60+Double.parseDouble(part);return Math.round(t*1000);
    }
}
