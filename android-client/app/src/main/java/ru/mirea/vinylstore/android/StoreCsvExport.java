package ru.mirea.vinylstore.android;

import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;

final class StoreCsvExport {
    private static final String PENDING_FILE = "storePendingCsv";
    private final StoreActivity activity;
    private final ActivityResultLauncher<String> picker;
    private File receiving;
    private OutputStream output;
    private String filename;
    private File pending;

    StoreCsvExport(StoreActivity activity, Bundle state) {
        this.activity = activity;
        String restored = state == null ? null : state.getString(PENDING_FILE);
        if (restored != null && restored.matches("spin-orders-[0-9]+\\.csv")) {
            pending = new File(activity.getCacheDir(), restored);
        }
        picker = activity.registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"), this::save);
    }

    void receive(String action, JSONObject payload) throws IOException, JSONException {
        switch (action) {
            case "csvStart" -> {
                cancelTransfer();
                if (pending != null) return;
                filename = payload.getString("name");
                if (!filename.matches("orders-\\d{4}-\\d{2}-\\d{2}\\.csv")) throw new IOException("Invalid CSV filename");
                receiving = File.createTempFile("spin-orders-", ".csv", activity.getCacheDir());
                output = Files.newOutputStream(receiving.toPath());
            }
            case "csvChunk" -> {
                if (output == null) return;
                String data = payload.getString("data");
                if (data.length() > 65536) throw new IOException("Invalid CSV chunk size");
                output.write(Base64.decode(data, Base64.NO_WRAP));
            }
            case "csvSave" -> {
                if (output == null) return;
                output.close();
                output = null;
                pending = receiving;
                receiving = null;
                try {
                    picker.launch(filename);
                } catch (ActivityNotFoundException failure) {
                    delete(pending);
                    pending = null;
                    activity.message("На устройстве нет приложения для сохранения файлов");
                }
            }
            case "csvCancel" -> cancelTransfer();
            default -> { }
        }
    }

    private void save(Uri destination) {
        File source = pending;
        pending = null;
        if (source == null) return;
        if (destination == null) {
            delete(source);
            return;
        }
        ((VinylStoreApplication) activity.getApplication()).worker.execute(() -> {
            String result = "CSV сохранён";
            try (OutputStream target = activity.getContentResolver().openOutputStream(destination, "wt")) {
                if (target == null) throw new IOException("Document is unavailable");
                Files.copy(source.toPath(), target);
            } catch (IOException | SecurityException failure) {
                result = "Не удалось сохранить CSV-файл";
            } finally {
                delete(source);
            }
            String text = result;
            activity.runOnUiThread(() -> activity.message(text));
        });
    }

    void saveState(Bundle state) {
        if (pending != null) state.putString(PENDING_FILE, pending.getName());
    }

    void cancelTransfer() {
        if (output != null) {
            try { output.close(); } catch (IOException ignored) { }
            output = null;
        }
        delete(receiving);
        receiving = null;
    }

    void close(boolean finishing) {
        cancelTransfer();
        if (finishing) delete(pending);
    }

    private static void delete(File file) {
        if (file != null) {
            try { Files.deleteIfExists(file.toPath()); } catch (IOException ignored) { }
        }
    }
}
