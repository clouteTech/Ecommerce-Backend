package com.shop.common.client;

import com.shop.common.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;

/**
 * Thin service-to-service REST client. Adds the internal key, applies timeouts, and maps downstream errors to ApiException
 * (4xx are passed on with the downstream code, anything else becomes 503 so callers fail closed).
 */
public class InternalClient {
    private final RestClient http;
    private final String name;

    public InternalClient(String name, String baseUrl, String internalKey) {
        this.name = name;
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(2000);
        f.setReadTimeout(5000);
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(f).defaultHeader("X-Internal-Key", internalKey).build();
    }

    @SuppressWarnings("unchecked")
    public <T> T post(String uri, Object body, Class<T> type) {
        try {
            return http.post().uri(uri).body(body == null ? Map.of() : body).retrieve().body(type);
        } catch (RestClientResponseException e) { throw map(e); }
        catch (Exception e) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", name + " is unavailable"); }
    }

    public <T> T get(String uri, Class<T> type) {
        try {
            return http.get().uri(uri).retrieve().body(type);
        } catch (RestClientResponseException e) { throw map(e); }
        catch (Exception e) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", name + " is unavailable"); }
    }

    private ApiException map(RestClientResponseException e) {
        HttpStatusCode s = e.getStatusCode();
        if (s.is4xxClientError()) {
            String code = "DOWNSTREAM_REJECTED"; String msg = name + " rejected the request";
            try {
                @SuppressWarnings("unchecked") Map<String, Object> b = e.getResponseBodyAs(Map.class);
                if (b != null) { if (b.get("code") != null) code = String.valueOf(b.get("code")); if (b.get("message") != null) msg = String.valueOf(b.get("message")); }
            } catch (Exception ignored) { }
            return new ApiException(HttpStatus.valueOf(s.value()), code, msg);
        }
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DOWNSTREAM_UNAVAILABLE", name + " failed");
    }
}