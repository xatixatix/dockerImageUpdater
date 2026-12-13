package com.adiossoftware.dockerbrowsermanager.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.adiossoftware.dockerbrowsermanager.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class GenericRegistryClient implements RegistryClient {

    private static final Logger log = LoggerFactory.getLogger(GenericRegistryClient.class);

    private record CacheEntry(NewestImage value, Instant expiresAt) {
    }

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final Duration ttl;

    public GenericRegistryClient(ObjectMapper objectMapper, AppProperties properties) {
        this.objectMapper = objectMapper;
        this.ttl = properties.registryCacheTtl();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public NewestImage findNewest(String imageReference) {
        RegistryReference reference = RegistryReference.parse(imageReference);
        if (reference.isDockerHub()) {
            return NewestImage.unknown("Docker Hub images are handled by the Docker Hub client");
        }
        String key = reference.registry() + "/" + reference.repository();
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.value();
        }

        try {
            NewestImage result = check(reference);
            cache.put(key, new CacheEntry(result, Instant.now().plus(ttl)));
            return result;
        } catch (Exception e) {
            log.warn("Unable to check registry {} for {}: {}", reference.registry(), imageReference, e.getMessage());
            NewestImage unknown = NewestImage.unknown(e.getMessage());
            cache.put(key, new CacheEntry(unknown, Instant.now().plusSeconds(60)));
            return unknown;
        }
    }

    private NewestImage check(RegistryReference reference) throws IOException, InterruptedException {
        String base = "https://" + reference.registry();
        Map<String, String> headers = new HashMap<>();

        HttpResponse<String> root = send(base + "/v2/", headers);
        if (root.statusCode() == 401) {
            String challenge = root.headers().firstValue("WWW-Authenticate").orElse("");
            Matcher realmMatcher = Pattern.compile("realm=\"([^\"]*)\"").matcher(challenge);
            String realm = realmMatcher.find() ? realmMatcher.group(1) : null;
            Matcher serviceMatcher = Pattern.compile("service=\"([^\"]*)\"").matcher(challenge);
            String service = serviceMatcher.find() ? serviceMatcher.group(1) : "";
            if (realm == null) {
                return NewestImage.unknown("registry requires authentication");
            }
            String scope = "repository:" + reference.repository() + ":pull";
            String separator = realm.contains("?") ? "&" : "?";
            String tokenUrl = realm + separator
                    + "service=" + encode(service)
                    + "&scope=" + encode(scope);
            HttpResponse<String> tokenResponse = send(tokenUrl, Map.of());
            if (tokenResponse.statusCode() != 200) {
                return NewestImage.unknown("registry authentication failed");
            }
            JsonNode token = objectMapper.readTree(tokenResponse.body());
            String bearer = token.path("token").asText("");
            if (bearer.isBlank()) {
                bearer = token.path("access_token").asText("");
            }
            if (bearer.isBlank()) {
                return NewestImage.unknown("registry token missing");
            }
            headers.put("Authorization", "Bearer " + bearer);
        } else if (root.statusCode() != 200 && root.statusCode() != 404) {
            return NewestImage.unknown("registry returned HTTP " + root.statusCode());
        }

        HttpResponse<String> tagsResponse = send(
                base + "/v2/" + reference.repository() + "/tags/list?n=1000", headers);
        if (tagsResponse.statusCode() == 401 || tagsResponse.statusCode() == 403) {
            return NewestImage.unknown("registry requires authentication");
        }
        if (tagsResponse.statusCode() == 404) {
            return NewestImage.unknown("repository not found");
        }
        if (tagsResponse.statusCode() != 200) {
            return NewestImage.unknown("registry returned HTTP " + tagsResponse.statusCode());
        }

        JsonNode tagsNode = objectMapper.readTree(tagsResponse.body()).path("tags");
        if (!tagsNode.isArray()) {
            return NewestImage.unknown("registry did not return a tag list");
        }
        List<String> tagNames = new ArrayList<>();
        tagsNode.forEach(node -> {
            if (node.isTextual()) {
                tagNames.add(node.asText());
            }
        });
        if (tagNames.isEmpty()) {
            return NewestImage.unknown("no tags");
        }

        String newestTag = selectNewestTag(tagNames);
        String accept = String.join(", ",
                "application/vnd.docker.distribution.manifest.list.v2+json",
                "application/vnd.oci.image.index.v1+json",
                "application/vnd.docker.distribution.manifest.v2+json",
                "application/vnd.oci.image.manifest.v1+json");
        Map<String, String> manifestHeaders = new HashMap<>(headers);
        manifestHeaders.put("Accept", accept);
        HttpResponse<String> manifest = send(
                base + "/v2/" + reference.repository() + "/manifests/" + encodeTag(newestTag),
                manifestHeaders);
        if (manifest.statusCode() == 401 || manifest.statusCode() == 403) {
            return NewestImage.unknown("registry requires authentication");
        }
        if (manifest.statusCode() != 200) {
            return NewestImage.unknown("manifest returned HTTP " + manifest.statusCode());
        }
        String digest = manifest.headers().firstValue("Docker-Content-Digest").orElse(null);
        return new NewestImage(newestTag, digest, reference.registry(), null);
    }

    private String selectNewestTag(List<String> tags) {
        List<String> versioned = tags.stream()
                .filter(tag -> Semver.parse(tag).isPresent())
                .toList();
        if (!versioned.isEmpty()) {
            Semver newest = versioned.stream()
                    .map(Semver::parse)
                    .filter(Optional::isPresent)
                    .map(Optional::get)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
            String exact = versioned.stream()
                    .filter(tag -> tag.equals(newest.toString()))
                    .findFirst()
                    .orElse(null);
            if (exact != null) {
                return exact;
            }
            return versioned.stream().filter(tag -> Semver.parse(tag).map(version -> version.equals(newest)).orElse(false))
                    .findFirst()
                    .orElse(versioned.get(0));
        }
        if (tags.contains("latest")) {
            return "latest";
        }
        return tags.get(0);
    }

    private HttpResponse<String> send(String url, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET();
        headers.forEach(builder::header);
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String encodeTag(String tag) {
        return URLEncoder.encode(tag, StandardCharsets.UTF_8).replace("+", "%20");
    }
}