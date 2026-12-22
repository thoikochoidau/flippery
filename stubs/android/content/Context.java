package android.content;
import android.view.Display;
public abstract class Context {
    public abstract Object getSystemService(String name);
    public abstract Context createDisplayContext(Display display);
}
