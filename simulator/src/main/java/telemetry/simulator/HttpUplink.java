package telemetry.simulator;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** The real uplink: {@code java.net.http.HttpClient} with JSON bodies. */
final class HttpUplink implements Uplink {

    private final HttpClient client;
    private final URI uri;
    private final Duration requestTimeout;

    HttpUplink(URI uri, Duration requestTimeout) {
        this.uri = uri;
        this.requestTimeout = requestTimeout;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public Result post(String body) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Result(response.statusCode(), response.body(), null);
        } catch (HttpTimeoutException e) {
            return Result.transportFailure("timeout");
        } catch (IOException e) {
            return Result.transportFailure(e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.transportFailure("interrupted");
        }
    }
}
