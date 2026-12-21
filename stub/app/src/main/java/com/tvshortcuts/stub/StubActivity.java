package com.tvshortcuts.stub;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

public class StubActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String target = null;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(getPackageName(), PackageManager.GET_META_DATA);
            if (ai.metaData != null) target = ai.metaData.getString("tvs_target");
            Intent i = null;
            if (target != null) {
                i = pm.getLeanbackLaunchIntentForPackage(target);
                if (i == null) i = pm.getLaunchIntentForPackage(target);
            }
            if (i == null) {
                Toast.makeText(this, "App not installed: " + target, Toast.LENGTH_LONG).show();
            } else {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
        } catch (Exception e) {
            Toast.makeText(this, "Could not open: " + target, Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
