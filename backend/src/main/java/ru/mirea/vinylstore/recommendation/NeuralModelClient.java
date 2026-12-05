package ru.mirea.vinylstore.recommendation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
class NeuralModelClient {
    private final ObjectMapper json;
    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    NeuralModelClient(ObjectMapper json, @Value("${recommendations.url:http://127.0.0.1:8091}") String url) {
        this.json = json;
        this.baseUrl = url.replaceAll("/+$", "");
    }

    JsonNode recommend(Object input) throws IOException, InterruptedException {
        return send(request("/recommend")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(input)))
            .build());
    }

    JsonNode forecast() throws IOException, InterruptedException {
        return send(request("/forecast").GET().build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(15));
    }

    private JsonNode send(HttpRequest request) throws IOException, InterruptedException {
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("Model returned HTTP " + response.statusCode());
        }
        JsonNode body = json.readTree(response.body());
        if (body == null || !body.isObject()) {
            throw new IOException("Invalid model response");
        }
        return body;
    }
}
