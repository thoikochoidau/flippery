package android.view;

import android.os.Looper;

public class BatchedInputEventReceiver extends InputEventReceiver {
    public BatchedInputEventReceiver(InputChannel inputChannel, Looper looper, Choreographer choreographer) {
        super(inputChannel, looper);
    }
}
