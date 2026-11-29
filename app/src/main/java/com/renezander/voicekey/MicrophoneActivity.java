package com.renezander.voicekey;

import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;

public final class MicrophoneActivity extends Activity {
    private long recording;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        recording = getIntent().getLongExtra("recording", 0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
    }

    @Override public void onResume() {
        super.onResume();
        DictationService service = DictationService.current;
        if (service == null || !service.startMicrophone(this, recording)) finish();
    }

    @Override public void onStop() {
        DictationService service = DictationService.current;
        if (service != null) service.microphoneHidden(this, recording);
        super.onStop();
    }
}
