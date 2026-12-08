package ru.mirea.vinylstore.android;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

final class VinylStoreModels {
    private VinylStoreModels() {}

    record Login(String email, String password, String clientType) {}
    record Refresh(String refreshToken) {}
    record PasswordChange(String currentPassword, String newPassword) {}
    record InitialPassword(String newPassword) {}
    record TemporaryPassword(String temporaryPassword) {}
    record CurrentUser(String id, String email, String displayName, Set<String> roles, boolean passwordChangeRequired) {
        boolean isAdmin() { return roles.contains("ADMIN"); }
        boolean canEditOrders() { return isAdmin() || roles.contains("MANAGER"); }
    }
    record AuthSession(String accessToken, String refreshToken, CurrentUser user) {}
    record Page<T>(List<T> content, int page, int totalPages, long totalElements, boolean last) {}
    record Order(String id, String externalId, String albumTitle, String artist, String customerName,
                 String email, String phone, String orderedOn, String recordId, String recordCode,
                 String status, BigDecimal totalPrice, boolean paid, String priorityLevel,
                 boolean archived, Set<String> tags, int quantity, long version) {}
    record OrderRequest(String externalId, String albumTitle, String artist, String customerName,
                        String email, String phone, String orderedOn, String recordId, String status,
                        BigDecimal totalPrice, boolean paid, Set<String> tags, int quantity, Long version) {}
    record Vinyl(String id, String code, String name, Integer releaseYear, String artist, String genre,
                 BigDecimal price, int stock, String cover, String description, boolean active,
                 long version, List<String> tags, List<String> images, int discountPercent) {}
    record VinylRequest(String code, String name, Integer releaseYear, String artist, String genre,
                        BigDecimal price, int stock, String cover, String description, boolean active,
                        Long version, List<String> tags, List<String> images, int discountPercent) {}
    record Note(String id, String authorId, String authorName, String body, boolean pinned, String createdAt,
                String updatedAt, long version) {}
    record NoteRequest(String body, boolean pinned, Long version) {}
    record NamedCount(String name, long count) {}
    record Analytics(long total, long active, long archived, long paidCount, BigDecimal averageTotalPrice,
                     List<NamedCount> byRecord, List<NamedCount> byStatus, List<NamedCount> byPriority) {}
    record BulkRequest(Set<String> ids, String action, String status, String tag) {}
    record BulkFailure(String id, String message) {}
    record BulkResult(int requested, int succeeded, List<BulkFailure> failures) {}
    record CsvIssue(long row, String field, String message) {}
    record CsvPreview(int totalRows, int validRows, int invalidRows, List<CsvIssue> issues) {}
    record CsvResult(int totalRows, int created, int updated, int skipped, List<CsvIssue> issues) {}
    record User(String id, String email, String displayName, boolean enabled, boolean passwordChangeRequired,
                Set<String> roles, long version) {}
    record CreateUser(String email, String displayName, String temporaryPassword, Set<String> roles) {}
    record UpdateUser(String email, String displayName, boolean enabled, Set<String> roles, long version) {}
    record AuditEvent(String actorEmail, String eventType, String entityType, String entityId, String summary,
                      String correlationId, String occurredAt) {}
}
