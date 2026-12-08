package ru.mirea.vinylstore.android;

import static ru.mirea.vinylstore.android.VinylStoreModels.*;

import java.util.List;
import okhttp3.MultipartBody;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.http.*;

interface VinylStoreApi {
    @POST("auth/login") Call<AuthSession> login(@Body Login body);
    @POST("auth/refresh") Call<AuthSession> refresh(@Body Refresh body);
    @POST("auth/logout") Call<Void> logout(@Body Refresh body);
    @GET("auth/me") Call<CurrentUser> me();
    @POST("auth/change-password") Call<Void> changePassword(@Body PasswordChange body);
    @POST("auth/change-initial-password") Call<Void> changeInitialPassword(@Body InitialPassword body);

    @GET("analytics/summary") Call<Analytics> analytics();
    @GET("orders") Call<Page<Order>> orders(@Query("q") String query, @Query("page") int page);
    @GET("orders/{id}") Call<Order> order(@Path("id") String id);
    @POST("orders") Call<Order> createOrder(@Body OrderRequest body);
    @PUT("orders/{id}") Call<Order> updateOrder(@Path("id") String id, @Body OrderRequest body);
    @DELETE("orders/{id}") Call<Order> archiveOrder(@Path("id") String id);
    @POST("orders/{id}/restore") Call<Order> restoreOrder(@Path("id") String id);
    @Headers("X-Confirm-Delete: PERMANENTLY_DELETE")
    @DELETE("orders/{id}/permanent") Call<Void> deleteOrder(@Path("id") String id);
    @POST("orders/bulk") Call<BulkResult> bulk(@Body BulkRequest body);
    @Multipart @POST("orders/import/preview")
    Call<CsvPreview> previewCsv(@Part MultipartBody.Part file, @Query("mode") String mode);
    @Multipart @POST("orders/import/apply")
    Call<CsvResult> importCsv(@Part MultipartBody.Part file, @Query("mode") String mode);
    @Headers("Accept: text/csv")
    @Streaming @GET("orders/export") Call<ResponseBody> exportCsv(@Query("q") String query);

    @GET("records") Call<List<Vinyl>> records(@Query("activeOnly") boolean activeOnly);
    @POST("records") Call<Vinyl> createRecord(@Body VinylRequest body);
    @PUT("records/{id}") Call<Vinyl> updateRecord(@Path("id") String id, @Body VinylRequest body);
    @PATCH("records/{id}/active")
    Call<Vinyl> setRecordActive(@Path("id") String id, @Query("active") boolean active,
                               @Query("version") long version);

    @GET("orders/{id}/notes") Call<List<Note>> notes(@Path("id") String id);
    @POST("orders/{id}/notes") Call<Note> createNote(@Path("id") String id, @Body NoteRequest body);
    @PUT("orders/{id}/notes/{note}")
    Call<Note> updateNote(@Path("id") String id, @Path("note") String note, @Body NoteRequest body);
    @DELETE("orders/{id}/notes/{note}") Call<Void> deleteNote(@Path("id") String id, @Path("note") String note);

    @GET("admin/users") Call<Page<User>> users(@Query("page") int page);
    @POST("admin/users") Call<User> createUser(@Body CreateUser body);
    @PUT("admin/users/{id}") Call<User> updateUser(@Path("id") String id, @Body UpdateUser body);
    @POST("admin/users/{id}/reset-password")
    Call<Void> resetPassword(@Path("id") String id, @Body TemporaryPassword body);
    @GET("admin/audit") Call<Page<AuditEvent>> audit(@Query("q") String query, @Query("page") int page);
}
