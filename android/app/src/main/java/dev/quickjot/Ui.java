package dev.quickjot;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.widget.Toast;

class Ui extends Activity implements Kit {
    @Override public Context getContext() { return this; }

    @Override protected void onResume() {
        super.onResume();
        getWindow().getDecorView().post(QuickjotAssistant::arrived);
    }

    void content(View root) {
        fit(getWindow(), root);
        setContentView(root);
    }

    boolean open(String link) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
            return true;
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app can open this link.", Toast.LENGTH_SHORT).show();
            return false;
        }
    }
}
