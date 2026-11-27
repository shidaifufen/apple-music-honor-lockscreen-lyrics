package local.applelyrics;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Reuse Kugou's song-identity checks, preloader and lyric update notifications. */
public final class KugouLyricsHook {
    private static final Pattern TIMED = Pattern.compile("(?m)^\\[\\d{2,}:\\d{2}\\.\\d{2,3}\\].+");
    private static String lastPublished = "";
    private static String timedSong="",timedLyrics="";
    private static String artworkSong="";
    private static Bitmap artwork;
    private static Bitmap albumArtwork;
    private static Object latestSession,latestMetadata;
    private static String loadingSong="";
    private static long artworkGeneration;
    private static final ScheduledExecutorService coverWorker=Executors.newSingleThreadScheduledExecutor();

    private static void log(String message) {XposedBridge.log("KugouHonorLyrics: "+message);}

    public static void install(XC_LoadPackage.LoadPackageParam p) throws Throwable {
        ClassLoader loader=p.classLoader;
        Class<?> remote=XposedHelpers.findClass("com.kugou.framework.player.j",loader);
        Class<?> data=XposedHelpers.findClass("com.kugou.framework.lyric.LyricData",loader);
        // This gate controls the existing full-lyrics metadata path and preloader.
        // It does not spoof Build.MANUFACTURER or enable an external lock screen.
        XposedHelpers.findAndHookMethod(remote,"B",XC_MethodReplacement.returnConstant(true));
        // Kugou otherwise filters ALBUM_ART on Honor, even when its cover is ready.
        XposedHelpers.findAndHookMethod("com.kugou.framework.player.e",loader,"y",XC_MethodReplacement.returnConstant(true));
        XposedHelpers.findAndHookMethod(remote,"L",data,new XC_MethodReplacement(){
            protected Object replaceHookedMethod(MethodHookParam param) throws Throwable {
                Object lyric=param.args[0];if(lyric==null)return null;
                try {
                    String lrc=toLrc((long[])XposedHelpers.callMethod(lyric,"q"),
                                    (String[][])XposedHelpers.callMethod(lyric,"C"));
                    return lrc.length()==0?null:lrc;
                } catch(Throwable error) {
                    log("Conversion failed: "+error);
                    return XposedBridge.invokeOriginalMethod(param.method,param.thisObject,param.args);
                }
            }
        });
        XposedHelpers.findAndHookMethod("android.media.session.MediaSession",null,"setMetadata",
            XposedHelpers.findClass("android.media.MediaMetadata",null),new XC_MethodHook(){
                protected void beforeHookedMethod(MethodHookParam param) {
                    if(param.args[0]==null){synchronized(KugouLyricsHook.class){lastPublished="";artworkSong="";loadingSong="";artwork=null;albumArtwork=null;latestMetadata=null;artworkGeneration++;}return;}
                    try {
                        Object metadata=param.args[0];
                        try {metadata=preserveArtwork(metadata,loader);}catch(Throwable error){log("Cover bridge failed: "+error);}
                        param.args[0]=metadata;
                        String raw=(String)XposedHelpers.callMethod(metadata,"getString","android.media.metadata.LYRIC");
                        String lrc=raw==null?"":raw;
                        if(lrc.trim().startsWith("{")){
                            Object json=XposedHelpers.newInstance(XposedHelpers.findClass("org.json.JSONObject",null),raw);
                            lrc=(String)XposedHelpers.callMethod(json,"optString","lyric","");
                        }
                        synchronized(KugouLyricsHook.class){
                            String song=songKey(metadata);
                            if(!song.equals(timedSong)){timedSong=song;timedLyrics="";}
                            if(TIMED.matcher(lrc).find())timedLyrics=lrc;
                            else lrc=timedLyrics;
                        }
                        if(lrc.isEmpty())return;
                        param.args[0]=AppleLyricsHook.augment(metadata,lrc);
                        String id=String.valueOf(XposedHelpers.callMethod(metadata,"getString","android.media.metadata.MEDIA_ID"));
                        String signature=id+":"+lrc.hashCode();
                        if(!signature.equals(lastPublished)){
                            lastPublished=signature;
                            Bitmap cover=(Bitmap)XposedHelpers.callMethod(metadata,"getBitmap","android.media.metadata.ALBUM_ART");
                            log("Published lyrics id="+id+" lines="+lrc.split("\n").length+" cover="+(cover==null?"none":cover.getWidth()+"x"+cover.getHeight()));
                        }
                    }catch(Throwable error){log("Metadata bridge failed: "+error);}
                }
                protected void afterHookedMethod(MethodHookParam param) {
                    if(param.hasThrowable() || param.args[0]==null)return;
                    try {
                        scheduleAlbumArtwork(param.thisObject,param.args[0],loader);
                        String lyric=(String)XposedHelpers.callMethod(param.args[0],"getString","android.honor.media.metadata.LYRICS_WHOLE");
                        if(lyric!=null && !lyric.isEmpty())AppleLyricsHook.refreshPlaybackState(param.thisObject,param.args[0]);
                    }catch(Throwable error){log("Metadata follow-up failed: "+error);}
                }
            });
        log("v0.2.5 loaded in "+p.processName);
    }

    private static synchronized Object preserveArtwork(Object metadata,ClassLoader loader) throws Throwable {
        String id=String.valueOf(XposedHelpers.callMethod(metadata,"getString","android.media.metadata.MEDIA_ID"));
        String song=songKey(metadata);
        if(!song.equals(artworkSong)){artworkSong=song;artwork=null;albumArtwork=null;}
        if(albumArtwork!=null && !albumArtwork.isRecycled())return withArtwork(metadata,albumArtwork);
        Bitmap cover=(Bitmap)XposedHelpers.callMethod(metadata,"getBitmap","android.media.metadata.ALBUM_ART");
        if(cover==null)cover=(Bitmap)XposedHelpers.callMethod(metadata,"getBitmap","android.media.metadata.ART");
        if(cover!=null && !cover.isRecycled()){
            artwork=cover.copy(Bitmap.Config.ARGB_8888,false);
            return withArtwork(metadata,artwork);
        }
        if(artwork==null || artwork.isRecycled()){
            // The application's cover cache is keyed by the exact current song ID.
            Object player=XposedHelpers.callStaticMethod(loader.loadClass("com.kugou.framework.service.util.PlaybackServiceUtil"),"s0");
            Object mix=XposedHelpers.getStaticObjectField(loader.loadClass("com.kugou.common.service.vivomixmedia.t"),"INSTANCE");
            String current=(String)XposedHelpers.callMethod(mix,"A",player);
            if(id.equals(current)){
                long mixId=((Number)XposedHelpers.callStaticMethod(loader.loadClass("com.kugou.framework.service.util.PlaybackServiceUtil"),"B1")).longValue();
                Object cache=XposedHelpers.callStaticMethod(loader.loadClass("com.kugou.framework.player.a"),"c");
                cover=(Bitmap)XposedHelpers.callMethod(cache,"b",mixId);
                if(cover!=null && !cover.isRecycled())artwork=cover.copy(Bitmap.Config.ARGB_8888,false);
            }
        }
        if(artwork==null || artwork.isRecycled())return metadata;
        return withArtwork(metadata,artwork);
    }

    private static Object withArtwork(Object metadata,Bitmap cover) throws Throwable {
        Object builder=XposedHelpers.newInstance(XposedHelpers.findClass("android.media.MediaMetadata$Builder",null),metadata);
        // Copying Kugou's metadata can inherit a 1-pixel bitmap limit. Reset it
        // before build(), otherwise the real cover becomes a solid color.
        try {XposedHelpers.callMethod(builder,"setBitmapDimensionLimit",640);}catch(NoSuchMethodError ignored){}
        XposedHelpers.callMethod(builder,"putBitmap","android.media.metadata.ALBUM_ART",cover);
        return XposedHelpers.callMethod(builder,"build");
    }

    private static String songKey(Object metadata) {
        return XposedHelpers.callMethod(metadata,"getString","android.media.metadata.MEDIA_ID")+"|"+
            XposedHelpers.callMethod(metadata,"getString","android.media.metadata.TITLE")+"|"+
            XposedHelpers.callMethod(metadata,"getString","android.media.metadata.ARTIST");
    }

    private static synchronized void scheduleAlbumArtwork(Object target,Object metadata,final ClassLoader loader) {
        latestSession=target;latestMetadata=metadata;
        final String song=songKey(metadata);
        if(song.equals(loadingSong))return;
        loadingSong=song;
        final long generation=++artworkGeneration;
        for(int delay:new int[]{0,1,3,8,15})coverWorker.schedule(new Runnable(){public void run(){
            loadAlbumArtwork(song,generation,loader);
        }},delay,TimeUnit.SECONDS);
    }

    private static void loadAlbumArtwork(final String song,final long generation,ClassLoader loader) {
        try {
            synchronized(KugouLyricsHook.class){
                if(generation!=artworkGeneration || !song.equals(artworkSong) || albumArtwork!=null)return;
            }
            Class<?> playback=loader.loadClass("com.kugou.framework.service.util.PlaybackServiceUtil");
            Object player=XposedHelpers.callStaticMethod(playback,"s0");
            if(player==null)return;
            Object mix=XposedHelpers.getStaticObjectField(loader.loadClass("com.kugou.common.service.vivomixmedia.t"),"INSTANCE");
            String id=(String)XposedHelpers.callMethod(mix,"A",player);
            synchronized(KugouLyricsHook.class){
                if(latestMetadata==null || !id.equals(XposedHelpers.callMethod(latestMetadata,"getString","android.media.metadata.MEDIA_ID")))return;
            }
            long album=((Number)XposedHelpers.callMethod(player,"X")).longValue();
            if(album<=0){try{album=Long.parseLong((String)XposedHelpers.callMethod(player,"L0"));}catch(Exception ignored){return;}}
            String path=(String)XposedHelpers.callStaticMethod(loader.loadClass("com.kugou.framework.service.ipc.iservice.lyravataropr.a"),"f");
            if(!albumPathMatches(path,album))return;
            File file=new File(path);
            if(!file.isFile() || file.length()>10*1024*1024)return;
            BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(path,options);
            if(options.outWidth<=0 || options.outHeight<=0)return;
            options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>640)options.inSampleSize*=2;
            options.inJustDecodeBounds=false;
            final Bitmap cover=BitmapFactory.decodeFile(path,options);
            if(cover==null)return;
            new Handler(Looper.getMainLooper()).post(new Runnable(){public void run(){
                synchronized(KugouLyricsHook.class){
                    if(generation!=artworkGeneration || !song.equals(artworkSong) || latestMetadata==null){cover.recycle();return;}
                    try {
                        albumArtwork=cover;
                        XposedHelpers.callMethod(latestSession,"setMetadata",withArtwork(latestMetadata,cover));
                        log("Restored local album artwork "+cover.getWidth()+"x"+cover.getHeight());
                    }catch(Throwable error){log("Album artwork publish failed: "+error);}
                }
            }});
        }catch(Throwable error){log("Album artwork lookup failed: "+error);}
    }

    public static boolean albumPathMatches(String path,long album) {
        return album>0 && path!=null && !path.contains("/../") &&
            path.contains("/Android/data/com.kugou.android.lite/files/kugou/.fssingerres/.album/") &&
            path.endsWith("/"+album+".jpg");
    }

    public static String toLrc(long[] starts,String[][] words) {
        if(starts==null || words==null)return "";
        StringBuilder out=new StringBuilder();
        for(int i=0;i<Math.min(starts.length,words.length);i++){
            if(starts[i]<0 || words[i]==null)continue;
            StringBuilder line=new StringBuilder();
            for(String word:words[i])if(word!=null)line.append(word);
            String text=line.toString().replace('\r',' ').replace('\n',' ').trim();
            if(text.length()==0)continue;
            long ms=starts[i];
            out.append(String.format(Locale.US,"[%02d:%02d.%03d]%s\n",ms/60000,(ms/1000)%60,ms%1000,text));
        }
        return out.toString();
    }
}
