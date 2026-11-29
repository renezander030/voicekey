package com.renezander.voicekey;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

public final class UpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            Updates.clearAfterInstall(context);
            Updates.schedule(context);
            return;
        }
        Updates.endInstall();
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Updates.clearAfterInstall(context);
        } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent next = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            if (next == null) {
                Updates.status(context, "Android could not open the installer");
                return;
            }
            Updates.prefs(context).edit().putString("confirmation", next.toUri(0)).apply();
            Updates.status(context, "Android requires confirmation");
            Updates.notifyConfirmation(context);
        } else {
            Updates.prefs(context).edit().remove("confirmation").apply();
            Updates.status(context, "Installation stopped. Check for updates to retry.");
        }
    }
}
