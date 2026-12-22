package android.app;

/** Compile-time stub. The real class comes from the phone's framework. */
public abstract class TaskStackListener {
    public TaskStackListener() {}
    public void onTaskStackChanged() {}
    public void onTaskFocusChanged(int taskId, boolean focused) {}
    public void onTaskDisplayChanged(int taskId, int newDisplayId) {}
}
