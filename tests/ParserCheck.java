import local.applelyrics.AppleLyricsHook;
import local.applelyrics.KugouLyricsHook;

public class ParserCheck {
    private static void check(String xml, String expected) throws Exception {
        String actual=AppleLyricsHook.convert(xml);
        if(!actual.equals(expected))throw new AssertionError("Expected "+expected+" but got "+actual);
    }
    public static void main(String[] args) throws Exception {
        String album="/storage/emulated/0/Android/data/com.kugou.android.lite/files/kugou/.fssingerres/.album/Album/7988791.jpg";
        if(!KugouLyricsHook.albumPathMatches(album,7988791))throw new AssertionError("album match");
        if(KugouLyricsHook.albumPathMatches(album,123) || KugouLyricsHook.albumPathMatches(null,7988791) ||
           KugouLyricsHook.albumPathMatches("/tmp/7988791.jpg",7988791) ||
           KugouLyricsHook.albumPathMatches(album.replace("Album/","../"),7988791))throw new AssertionError("wrong album accepted");
        String kugou=KugouLyricsHook.toLrc(new long[]{0,1234,60000,-1,120000},
            new String[][]{{"hello"," world"},{"next\nline"},{"minute"},{"skip"},{null,"last"}});
        if(!kugou.equals("[00:00.000]hello world\n[00:01.234]next line\n[01:00.000]minute\n[02:00.000]last\n"))throw new AssertionError(kugou);
        if(!KugouLyricsHook.toLrc(null,null).isEmpty())throw new AssertionError("null lyrics");
        if(!KugouLyricsHook.toLrc(new long[]{1000,2000},new String[][]{{"only"}}).equals("[00:01.000]only\n"))throw new AssertionError("mismatched arrays");
        check("<tt xmlns='http://www.w3.org/ns/ttml'><body><div><p begin='39.737'>first</p><p begin='1:01.348'>second</p></div></body></tt>",
              "[00:39.737]first\n[01:01.348]second\n");
        check("<tt xmlns='http://www.w3.org/ns/ttml' xmlns:ttm='http://www.w3.org/ns/ttml#metadata'><body><p begin='1200ms'><span>original</span><span ttm:role='x-translation'>translation</span></p><p begin='2s'>next &amp; last</p></body></tt>",
              "[00:01.200]original\n[00:02.000]next & last\n");
        check("<tt xmlns='http://www.w3.org/ns/ttml'><body><p>static text only</p></body></tt>", "");
        try {AppleLyricsHook.convert("<!DOCTYPE tt [<!ENTITY x 'x'>]><tt/>");throw new AssertionError("DOCTYPE accepted");}
        catch(IllegalArgumentException expected) {}
        System.out.println("PASS: Kugou timestamps/words/nulls, TTML timed lines, nested spans, translations, XML entities, static lyrics, unsafe declarations");
    }
}
