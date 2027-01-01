package com.relay.phonelink;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;

public class InstallReceiver extends BroadcastReceiver {
    static final String ACTION = "com.relay.phonelink.INSTALL_RESULT";

    @Override public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent approval = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class)
                    : intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (approval != null) {
                MainActivity.installApproval(approval);
                return;
            }
        }
        MainActivity.endInstallResult();
        String message = status == PackageInstaller.STATUS_SUCCESS ? "App installed" :
                status == PackageInstaller.STATUS_FAILURE_ABORTED ? "Installation canceled" :
                        "Android could not install this package";
        Toast.makeText(context,message,Toast.LENGTH_LONG).show();
    }
}
