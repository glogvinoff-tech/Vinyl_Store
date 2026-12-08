package ru.mirea.vinylstore.android;

import android.app.Application;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VinylStoreApplication extends Application {
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    VinylSession session;

    @Override public void onCreate() {
        super.onCreate();
        session = new VinylSession(this);
    }
}
