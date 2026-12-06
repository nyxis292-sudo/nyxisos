package com.nyxis.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

public class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent a = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (a != null) {
                a.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(a);
            }
        } else if (st == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(c, "Đã cài xong", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(c, "Cài lỗi: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show();
        }
    }
}
