package local.applelyrics.bridge;
import java.util.function.Consumer;
public final class LyricsContinuation extends gi.c {
    private final Consumer<Object> callback;
    public LyricsContinuation(kotlin.coroutines.Continuation parent, Consumer<Object> callback) {super(parent);this.callback=callback;}
    public Object invokeSuspend(Object result) {callback.accept(result);return result;}
}
