package com.iptvcollector;

import android.app.Application;

import com.iptvcollector.core.Logx;
import com.iptvcollector.net.Tls;

/** Application entry point. Intentionally does no disk or network I/O here. */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        Logx.init(this);
        // Android 6 needs the bundled CA store for modern HTTPS sources.
        Tls.ensure(this);
    }
}
