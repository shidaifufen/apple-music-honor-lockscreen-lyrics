package local.applelyrics;

import android.graphics.Bitmap;
import java.util.Locale;
import java.util.regex.Pattern;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Reuse Kugou's song-identity checks, preloader and lyric update notifications. */
public final class KugouLyricsHook {
    private static final Pattern TIMED = Pattern.compile("(?m)^\\[\\d{2,}:\\d{2}\\.\\d{2,3}\\].+");
    private static String lastPublished = "";
    private static String artworkSong="";
    private static Bitmap artwork;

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
                    if(param.args[0]==null){lastPublished="";return;}
                    try {
                        Object metadata=param.args[0];
                        try {metadata=preserveArtwork(metadata,loader);}catch(Throwable error){log("Cover bridge failed: "+error);}
                        param.args[0]=metadata;
                        String raw=(String)XposedHelpers.callMethod(metadata,"getString","android.media.metadata.LYRIC");
                        if(raw==null || raw.length()==0)return;
                        String lrc=raw;
                        if(raw.trim().startsWith("{")){
                            Object json=XposedHelpers.newInstance(XposedHelpers.findClass("org.json.JSONObject",null),raw);
                            lrc=(String)XposedHelpers.callMethod(json,"optString","lyric","");
                        }
                        if(!TIMED.matcher(lrc).find())return;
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
            });
        log("v0.2.3 loaded in "+p.processName);
    }

    private static synchronized Object preserveArtwork(Object metadata,ClassLoader loader) throws Throwable {
        String id=String.valueOf(XposedHelpers.callMethod(metadata,"getString","android.media.metadata.MEDIA_ID"));
        String song=id+"|"+XposedHelpers.callMethod(metadata,"getString","android.media.metadata.TITLE")+"|"+
                    XposedHelpers.callMethod(metadata,"getString","android.media.metadata.ARTIST");
        if(!song.equals(artworkSong)){artworkSong=song;artwork=null;}
        Bitmap cover=(Bitmap)XposedHelpers.callMethod(metadata,"getBitmap","android.media.metadata.ALBUM_ART");
        if(cover==null)cover=(Bitmap)XposedHelpers.callMethod(metadata,"getBitmap","android.media.metadata.ART");
        if(cover!=null && !cover.isRecycled()){
            artwork=cover.copy(Bitmap.Config.ARGB_8888,false);
            return metadata;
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
        Object builder=XposedHelpers.newInstance(XposedHelpers.findClass("android.media.MediaMetadata$Builder",null),metadata);
        XposedHelpers.callMethod(builder,"putBitmap","android.media.metadata.ALBUM_ART",artwork);
        return XposedHelpers.callMethod(builder,"build");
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
