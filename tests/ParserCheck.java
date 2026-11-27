import local.applelyrics.AppleLyricsHook;

public class ParserCheck {
    private static void check(String xml, String expected) throws Exception {
        String actual=AppleLyricsHook.convert(xml);
        if(!actual.equals(expected))throw new AssertionError("Expected "+expected+" but got "+actual);
    }
    public static void main(String[] args) throws Exception {
        check("<tt xmlns='http://www.w3.org/ns/ttml'><body><div><p begin='39.737'>first</p><p begin='1:01.348'>second</p></div></body></tt>",
              "[00:39.737]first\n[01:01.348]second\n");
        check("<tt xmlns='http://www.w3.org/ns/ttml' xmlns:ttm='http://www.w3.org/ns/ttml#metadata'><body><p begin='1200ms'><span>original</span><span ttm:role='x-translation'>translation</span></p><p begin='2s'>next &amp; last</p></body></tt>",
              "[00:01.200]original\n[00:02.000]next & last\n");
        check("<tt xmlns='http://www.w3.org/ns/ttml'><body><p>static text only</p></body></tt>", "");
        try {AppleLyricsHook.convert("<!DOCTYPE tt [<!ENTITY x 'x'>]><tt/>");throw new AssertionError("DOCTYPE accepted");}
        catch(IllegalArgumentException expected) {}
        System.out.println("PASS: timed lines, nested spans, translations, XML entities, static lyrics, unsafe declarations");
    }
}
