package ru.mirea.vinylstore.recommendation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.mirea.vinylstore.domain.VinylRecord;
import ru.mirea.vinylstore.dto.RecordDtos.RecordResponse;
import ru.mirea.vinylstore.repository.VinylRecordRepository;
import ru.mirea.vinylstore.service.RecordService;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class RecommendationService {
    private final VinylRecordRepository records;
    private final NeuralModelClient models;

    public RecommendationService(VinylRecordRepository records, NeuralModelClient models) {
        this.records = records;
        this.models = models;
    }

    public record Pick(RecordResponse record, double score, String reason) {}
    public record Promotion(String title, String explanation, List<Pick> items) {}
    public record Result(String mode, String dataSource, String generatedAt, String timeZone,
                         List<Pick> items, Promotion promotion, JsonNode training) {}

    private record CatalogItem(String id, String genre, BigDecimal price, int discountPercent, int stock,
                               String name, String artist) {
        static CatalogItem from(VinylRecord record) {
            return new CatalogItem(record.getId().toString(), Objects.toString(record.getGenre(), ""),
                record.getPrice(), record.getDiscountPercent(), record.getStock(),
                record.getName(), record.getArtist());
        }
    }

    private record ModelRequest(List<CatalogItem> records, Set<String> genres, int limit) {}

    public Result recommend(Set<String> tastes, int limit) {
        String mode = tastes.isEmpty() ? "DISCOVERY" : "PERSONALIZED";
        List<CatalogItem> catalog = new ArrayList<>();
        Map<String, VinylRecord> available = new HashMap<>();
        for (VinylRecord record : records.findByActiveTrueOrderByCodeAsc()) {
            if (!record.isActive()) {
                continue;
            }
            CatalogItem item = CatalogItem.from(record);
            catalog.add(item);
            if (item.stock() > 0) {
                available.put(item.id(), record);
            }
        }
        if (catalog.isEmpty()) {
            return new Result(mode, "SYNTHETIC", null, "Europe/Moscow", List.of(), null, null);
        }

        try {
            // Python получает карточки и выбранные жанры. Учебная история хранится у моделей.
            JsonNode body = models.recommend(new ModelRequest(catalog, tastes, limit));
            List<Pick> picks = resolve(body.path("items"), available, limit, false);
            JsonNode offer = body.path("promotion");
            List<Pick> deals = resolve(offer.path("items"), available, 3, true);
            Promotion promotion = deals.isEmpty() ? null : new Promotion(offer.path("title").asText(),
                "Нейросеть выбрала действующие скидки каталога с учётом вашего вкуса, даты и времени. Цена сохранится в корзине.",
                deals);
            return new Result(mode, "SYNTHETIC", body.path("generatedAt").asText(),
                "Europe/Moscow", picks, promotion, body.get("training"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | IllegalArgumentException e) {
            throw unavailable();
        }
    }

    private static List<Pick> resolve(JsonNode items, Map<String, VinylRecord> catalog, int limit,
                                      boolean discountedOnly) throws IOException {
        if (!items.isArray()) {
            throw new IOException("Invalid recommendation response");
        }
        List<Pick> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode item : items) {
            String id = item.path("recordId").asText();
            VinylRecord record = catalog.get(id);
            double score = item.path("score").asDouble(Double.NaN);
            if (record == null || !Double.isFinite(score) || score < 0 || score > 1
                || (discountedOnly && record.getDiscountPercent() <= 0) || !seen.add(id)) {
                continue;
            }
            // Из ответа модели берём оценку и причину. Карточку с ценой строит магазин.
            result.add(new Pick(RecordService.toResponse(record), score, item.path("reason").asText()));
            if (result.size() == limit) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Музыкальный помощник временно недоступен");
    }
}
