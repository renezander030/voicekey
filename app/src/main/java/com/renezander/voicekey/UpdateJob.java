package com.renezander.voicekey;

import android.app.job.JobParameters;
import android.app.job.JobService;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UpdateJob extends JobService {
    private AtomicBoolean stopped;

    @Override public boolean onStartJob(JobParameters params) {
        AtomicBoolean cancellation = new AtomicBoolean();
        stopped = cancellation;
        Updates.check(this, false, () -> {
            if (!cancellation.get()) jobFinished(params, false);
        }, cancellation::get);
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (stopped != null) stopped.set(true);
        return true;
    }
}
