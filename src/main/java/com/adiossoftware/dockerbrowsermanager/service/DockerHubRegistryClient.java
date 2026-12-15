package com.adiossoftware.dockerbrowsermanager.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.adiossoftware.dockerbrowsermanager.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component
public class DockerHubRegistryClient implements RegistryClient {

    private static final Logger log = LoggerFactory.getLogger(DockerHubRegistryClient.class);
    private static final int MAX_PAGES = 10;
    private static final String REPOSITORY_NOT_FOUND = "repository not found";
    private static final String SKIPPED_NOT_FOUND =
            "repository not found (skipped; retry on 24h/manual check)";

    private record Tag(String name, String digest, String lastUpdated) {
    }

    private record Versioned(Tag tag, Semver version) {
    }

    private record CacheEntry(NewestImage value, Instant expiresAt) {
    }

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final Set<String> notFoundRepositories = ConcurrentHashMap.newKeySet();
    private final Duration ttl;

    public DockerHubRegistryClient(ObjectMapper objectMapper, AppProperties properties) {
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
        if (!reference.isDockerHub()) {
            return NewestImage.unknown("not a Docker Hub image");
        }
        String key = reference.namespace() + "/" + reference.repository();
        if (notFoundRepositories.contains(key)) {
            return NewestImage.unknown(SKIPPED_NOT_FOUND);
        }
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.value();
        }

        try {
            List<Tag> tags = fetchTags(key);
            NewestImage newest = selectNewest(tags);
            cache.put(key, new CacheEntry(newest, Instant.now().plus(ttl)));
            return newest;
        } catch (IllegalArgumentException e) {
            if (REPOSITORY_NOT_FOUND.equals(e.getMessage())) {
                notFoundRepositories.add(key);
                log.warn("Repository not found: {} (skipping until restart/manual check or 24h Docker Hub retry)",
                        key);
                return NewestImage.unknown(SKIPPED_NOT_FOUND);
            }
            log.warn("Unable to check Docker Hub for {}/{}: {}", key, imageReference, e.getMessage());
            NewestImage unknown = NewestImage.unknown(e.getMessage());
            cache.put(key, new CacheEntry(unknown, Instant.now().plusSeconds(60)));
            return unknown;
        } catch (Exception e) {
            log.warn("Unable to check Docker Hub for {}/{}: {}", key, imageReference, e.getMessage());
            NewestImage unknown = NewestImage.unknown(e.getMessage());
            cache.put(key, new CacheEntry(unknown, Instant.now().plusSeconds(60)));
            return unknown;
        }
    }

    @Override
    public void clearCache() {
        cache.clear();
        notFoundRepositories.clear();
    }

    @Override
    public void clearValueCaches() {
        cache.clear();
    }

    private List<Tag> fetchTags(String repository) throws IOException, InterruptedException {
        List<Tag> tags = new ArrayList<>();
        String url = "https://hub.docker.com/v2/repositories/" + repository
                + "/tags?page_size=100&ordering=last_updated&page=1";

        for (int page = 0; page < MAX_PAGES; page++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json")
                    .header("User-Agent", "DockerBrowserManager/1.0")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int statusCode = response.statusCode();
            if (statusCode == 404) {
                throw new IllegalArgumentException("repository not found");
            }
            if (statusCode == 401 || statusCode == 403) {
                throw new IllegalStateException("Docker Hub access denied");
            }
            if (statusCode == 429) {
                throw new IllegalStateException("Docker Hub rate limit reached");
            }
            if (statusCode != 200) {
                throw new IllegalStateException("Docker Hub returned HTTP " + statusCode);
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode results = root.path("results");
            if (results.isArray()) {
                for (JsonNode node : results) {
                    String name = node.path("name").asText("");
                    if (name.isBlank()) {
                        continue;
                    }
                    String digest = node.path("digest").asText("");
                    if (digest.isBlank()) {
                        digest = firstImageDigest(node);
                    }
                    String lastUpdated = node.path("last_updated").asText("");
                    if (lastUpdated.isBlank()) {
                        lastUpdated = lastPush(node);
                    }
                    // The Hub API does not reliably populate a tag status, so all
                    // returned tags are considered; the newest version wins below.
                    tags.add(new Tag(name, digest, lastUpdated));
                }
            }

            JsonNode next = root.path("next");
            if (next == null || next.isNull() || next.asText().isBlank()) {
                break;
            }
            url = next.asText();
        }
        return tags;
    }

    private NewestImage selectNewest(List<Tag> tags) {
        if (tags.isEmpty()) {
            return NewestImage.unknown("no active tags");
        }

        Optional<Tag> latest = tags.stream().filter(tag -> tag.name().equals("latest")).findFirst();
        List<Versioned> versioned = new ArrayList<>();
        for (Tag tag : tags) {
            Semver.parse(tag.name()).ifPresent(version -> versioned.add(new Versioned(tag, version)));
        }

        if (!versioned.isEmpty()) {
            Semver newest = versioned.stream()
                    .map(Versioned::version)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
            List<Tag> matching = versioned.stream()
                    .filter(versionedTag -> versionedTag.version().equals(newest))
                    .map(Versioned::tag)
                    .toList();
            List<String> preferred = List.of(newest.full(), newest.base());
            Tag chosen = matching.stream()
                    .filter(tag -> preferred.contains(tag.name()))
                    .findFirst()
                    .orElseGet(() -> latest
                            .filter(tag -> Semver.parse(tag.name()).filter(version -> version.equals(newest)).isPresent())
                            .orElseGet(() -> matching.stream()
                                    .filter(tag -> {
                                        String name = tag.name().toLowerCase();
                                        return !name.contains("alpine") && !name.contains("slim");
                                    })
                                    .findFirst()
                                    .orElse(matching.get(0))));
            return toNewest(chosen);
        }

        if (latest.isPresent()) {
            return toNewest(latest.get());
        }

        Tag chosen = tags.stream()
                .max(Comparator.comparing(tag -> parseInstant(tag.lastUpdated())))
                .orElse(tags.get(0));
        return toNewest(chosen);
    }

    private NewestImage toNewest(Tag tag) {
        return new NewestImage(tag.name(), tag.digest, "Docker Hub", null);
    }

    private String firstImageDigest(JsonNode node) {
        JsonNode images = node.path("images");
        if (images.isArray()) {
            for (JsonNode image : images) {
                String digest = image.path("digest").asText("");
                if (!digest.isBlank()) {
                    return digest;
                }
            }
        }
        return "";
    }

    private String lastPush(JsonNode node) {
        JsonNode images = node.path("images");
        if (images.isArray() && images.size() > 0) {
            return images.get(0).path("last_pushed").asText("");
        }
        return "";
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(value);
        } catch (Exception e) {
            return Instant.EPOCH;
        }
    }
}