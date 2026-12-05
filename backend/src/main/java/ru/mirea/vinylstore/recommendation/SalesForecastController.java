package ru.mirea.vinylstore.recommendation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
public class SalesForecastController {
    private final NeuralModelClient models;

    public SalesForecastController(NeuralModelClient models) {
        this.models = models;
    }

    @GetMapping("/api/analytics/forecast")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<?> forecast() {
        try {
            JsonNode body = models.forecast();
            if (!"SYNTHETIC".equals(body.path("dataSource").asText()) || !body.path("forecast").path("months").isArray()) {
                return unavailable();
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (IOException | IllegalArgumentException e) {
            return unavailable();
        }
    }

    private ResponseEntity<?> unavailable() {
        return ResponseEntity.status(503).cacheControl(CacheControl.noStore())
            .body(Map.of("message", "Прогноз временно недоступен. Проверьте Python-сервис."));
    }
}
