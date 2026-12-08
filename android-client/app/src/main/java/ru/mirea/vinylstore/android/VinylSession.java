package ru.mirea.vinylstore.android;

import static ru.mirea.vinylstore.android.VinylStoreModels.*;

import android.content.Context;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

final class VinylSession {
    private final RefreshTokenStore tokens;
    private final VinylStoreApi authApi;
    final VinylStoreApi api;
    private volatile AuthSession current;

    VinylSession(Context context) {
        tokens = new RefreshTokenStore(context);
        OkHttpClient transport = new OkHttpClient.Builder()
                .callTimeout(50, TimeUnit.SECONDS)
                .followRedirects(false)
                .addInterceptor(chain -> chain.proceed(chain.request().newBuilder()
                        .header("X-Correlation-ID", UUID.randomUUID().toString()).build()))
                .build();
        authApi = api(transport);
        api = api(transport.newBuilder()
                .addInterceptor(chain -> {
                    AuthSession session = current;
                    Request request = chain.request();
                    return chain.proceed(session == null ? request : request.newBuilder()
                            .header("Authorization", bearer(session)).build());
                })
                .authenticator(this::authenticate)
                .build());
    }

    private static VinylStoreApi api(OkHttpClient client) {
        return new Retrofit.Builder().baseUrl(BuildConfig.API_BASE_URL).client(client)
                .addConverterFactory(GsonConverterFactory.create()).build().create(VinylStoreApi.class);
    }

    CurrentUser user() {
        AuthSession session = current;
        return session == null ? null : session.user();
    }

    synchronized void login(String email, String password) throws IOException {
        accept(execute(authApi.login(new Login(email, password, "NATIVE"))));
    }

    synchronized void restore() throws IOException {
        if (current == null) refresh();
    }

    synchronized void changePassword(boolean initial, String oldPassword, String newPassword) throws IOException {
        if (initial) {
            execute(api.changeInitialPassword(new InitialPassword(newPassword)));
            refresh();
        } else {
            execute(api.changePassword(new PasswordChange(oldPassword, newPassword)));
            clear();
        }
    }

    synchronized CurrentUser refreshUser() throws IOException {
        refresh();
        return user();
    }

    synchronized void logout() throws IOException {
        try {
            String token = tokens.read();
            if (token != null) execute(authApi.logout(new Refresh(token)));
        } finally {
            clear();
        }
    }

    private synchronized Request authenticate(okhttp3.Route route, okhttp3.Response response) throws IOException {
        if (response.priorResponse() != null || current == null) return null;
        if ("AUTHENTICATION_FAILED".equals(errorCode(response.peekBody(8192).string()))) return null;
        String rejected = response.request().header("Authorization");
        if (rejected == null) return null;
        if (bearer(current).equals(rejected)) refresh();
        if (current == null) return null;
        return response.request().newBuilder().header("Authorization", bearer(current)).build();
    }

    private void refresh() throws IOException {
        try {
            String token = tokens.read();
            if (token == null) {
                clear();
                return;
            }
            accept(execute(authApi.refresh(new Refresh(token))));
        } catch (IOException | RuntimeException failure) {
            clear();
            throw failure;
        }
    }

    private void accept(AuthSession session) throws IOException {
        if (session == null || session.accessToken() == null || session.refreshToken() == null
                || session.user() == null) throw new IOException("Сервер не вернул данные сессии.");
        tokens.write(session.refreshToken());
        current = new AuthSession(session.accessToken(), null, session.user());
    }

    private void clear() {
        current = null;
        tokens.clear();
    }

    private static String bearer(AuthSession session) {
        return "Bearer " + session.accessToken();
    }

    static <T> T execute(Call<T> call) throws IOException {
        Response<T> response = call.execute();
        if (response.isSuccessful()) return response.body();
        try (ResponseBody error = response.errorBody()) {
            String message = error == null ? null : errorField(error.string(), "message");
            throw new ApiException(message == null ? "Ошибка сервера (HTTP " + response.code() + ")" : message);
        }
    }

    private static String errorCode(String json) {
        return errorField(json, "code");
    }

    private static String errorField(String json, String field) {
        try {
            JsonObject error = JsonParser.parseString(json).getAsJsonObject();
            return error.has(field) && error.get(field).isJsonPrimitive() ? error.get(field).getAsString() : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    static final class ApiException extends IOException {
        ApiException(String message) { super(message); }
    }
}
