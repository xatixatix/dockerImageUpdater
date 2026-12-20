package com.adiossoftware.dockerbrowsermanager.service;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.adiossoftware.dockerbrowsermanager.config.AppProperties;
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
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class GenericRegistryClient implements RegistryClient {

    private final int maxTagPages;

    private static final String REPOSITORY_NOT_FOUND = "repository not found";
    private static final String SKIPPED_NOT_FOUND =
            "repository not found (skipped; retry on manual check/restart)";

    private record CacheEntry(NewestImage value, Instant expiresAt) {
    }

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ConcurrentMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final Set<String> notFoundRepositories = ConcurrentHashMap.newKeySet();
    private final Duration ttl;

    public GenericRegistryClient(ObjectMapper objectMapper, AppProperties properties) {
        this.objectMapper = objectMapper;
        this.ttl = properties.registryCacheTtl();
        this.maxTagPages = properties.registryMaxTagPages();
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
        if (notFoundRepositories.contains(key)) {
            return NewestImage.unknown(SKIPPED_NOT_FOUND);
        }
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.value();
        }

        try {
            NewestImage result = check(reference);
            cache.put(key, new CacheEntry(result, Instant.now().plus(ttl)));
            return result;
        } catch (Exception e) {
            if (REPOSITORY_NOT_FOUND.equals(e.getMessage())) {
                notFoundRepositories.add(key);
                log.warn("Repository not found: {} (skipping until restart/manual check)",
                        imageReference);
                return NewestImage.unknown(SKIPPED_NOT_FOUND);
            }
            log.warn("Unable to check registry {} for {}: {}", reference.registry(), imageReference,
                    e.getMessage());
            NewestImage unknown = NewestImage.unknown(e.getMessage());
            cache.put(key, new CacheEntry(unknown, Instant.now().plusSeconds(60)));
            return unknown;
        }
    }

    @Override
    public void clearValueCaches() {
        cache.clear();
    }

    @Override
    public void clearCache() {
        cache.clear();
        notFoundRepositories.clear();
    }

    private NewestImage check(RegistryReference reference) throws IOException, InterruptedException {
        String base = "https://" + reference.registry();
        Map<String, String> headers = new HashMap<>();

        HttpResponse<String> root = send(base + "/v2/", headers);
        if (root.statusCode() == 401) {
            String challenge = root.headers().firstValue("WWW-Authenticate").orElse("");
            Matcher realmMatcher = Pattern.compile("realm=\\\"([^\\\"]*)\\\"").matcher(challenge);
            String realm = realmMatcher.find() ? realmMatcher.group(1) : null;
            Matcher serviceMatcher = Pattern.compile("service=\\\"([^\\\"]*)\\\"").matcher(challenge);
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

        String firstUrl = base + "/v2/" + reference.repository() + "/tags/list?n=1000";

        TagPage first = fetchTagPage(firstUrl, headers);
                LoadedTags loaded = loadAllTags(first, reference.repository(), base, headers);

                if (loaded.truncated()) {
                    return NewestImage.unknown("tag list truncated after " + loaded.pages()
                            + " pages; increase app.registry-max-tag-pages to see newer tags");
                }

                List<String> tagNames = loaded.tags();
                int pages = loaded.pages();
                if (tagNames.isEmpty()) {
                    return NewestImage.unknown("no tags");
                }
                if (pages > 1) {
                    log.info("Loaded {} tags from {} pages for {}", tagNames.size(), pages, reference.repository());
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

    private record TagPage(List<String> tags, String link) {
    }

    private record LoadedTags(List<String> tags, int pages, boolean truncated) {
    }

    private TagPage fetchTagPage(String url, Map<String, String> headers) throws IOException, InterruptedException {
        HttpResponse<String> response = send(url, headers);
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IOException("registry requires authentication");
        }
        if (response.statusCode() == 404) {
            throw new IOException("repository not found");
        }
        if (response.statusCode() != 200) {
            throw new IOException("registry returned HTTP " + response.statusCode());
        }
        JsonNode tagsNode = objectMapper.readTree(response.body()).path("tags");
        if (!tagsNode.isArray()) {
            throw new IOException("registry did not return a tag list");
        }
        List<String> tags = new ArrayList<>();
        tagsNode.forEach(node -> {
            if (node.isTextual()) {
                tags.add(node.asText());
            }
        });
        String link = response.headers().firstValue("Link").orElse("");
        return new TagPage(tags, link);
    }

    private LoadedTags loadAllTags(TagPage first, String repository, String base, Map<String, String> headers)
            throws IOException, InterruptedException {
        List<String> tagNames = new ArrayList<>(first.tags());
        String next = nextPageUrl(first.link(), base);
        int pages = 1;
                boolean truncated = false;
                while (next != null) {
                    if (pages >= maxTagPages) {
                        truncated = true;
                        log.warn("Tag pagination limit reached for {} after {} pages; newer tags may not be loaded",
                                repository, pages);
                        break;
                    }
            TagPage page = fetchTagPage(next, headers);
            tagNames.addAll(page.tags());
            pages++;
            next = nextPageUrl(page.link(), base);
            if (pages % 10 == 0) {
                log.debug("Collected {} tags after {} pages", tagNames.size(), pages);
            }
        }
        return new LoadedTags(tagNames, pages, truncated);
    }

    private String selectNewestTag(List<String> tags) {
        List<String> versioned = tags.stream()
                .filter(tag -> Semver.parse(tag).isPresent())
                .toList();
        List<String> stable = versioned.stream()
                .filter(tag -> !isPreRelease(tag))
                .toList();
        List<String> candidates = stable.isEmpty() ? versioned : stable;
        if (!candidates.isEmpty()) {
            Semver newest = candidates.stream()
                    .map(Semver::parse)
                    .filter(Optional::isPresent)
                    .map(Optional::get)
                    .max(Comparator.naturalOrder())
                    .orElseThrow();
            String exact = candidates.stream()
                    .filter(tag -> tag.equals(newest.toString()))
                    .findFirst()
                    .orElse(null);
            if (exact != null) {
                return exact;
            }
            return candidates.stream().filter(tag -> Semver.parse(tag).map(version -> version.equals(newest)).orElse(false))
                    .findFirst()
                    .orElse(candidates.get(0));
        }
        if (tags.contains("latest")) {
            return "latest";
        }
        return tags.get(0);
    }

    private static final Set<String> IMAGE_VARIANT_SUFFIXES = Set.of(
                "alpine", "debian", "bookworm", "trixie", "slim", "windowsservercore",
                "jammy", "noble", "focal", "bionic", "lts", "runtime", "builder", "upgrade"
        );

        private static boolean isPreRelease(String tag) {
            if (tag == null) {
                return false;
            }
            String value = tag.split("\\+", 2)[0];
            int dash = value.indexOf('-');
            if (dash < 0) {
                return false;
            }
            String suffix = value.substring(dash + 1).toLowerCase(Locale.ROOT);
            if (isKnownImageVariant(suffix)) {
                return false;
            }
            return suffix.matches("(?:(?:\\d+-)?(?:alpha|beta|pre|rc|dev)\\.?.*)|.*-(?:alpha|beta|pre|rc|dev)\\..*");
        }

        private static boolean isKnownImageVariant(String suffix) {
            return IMAGE_VARIANT_SUFFIXES.contains(suffix)
                    || suffix.startsWith("vectorchord")
                    || suffix.startsWith("pgvector")
                    || suffix.startsWith("pgvectors");
        }

    private String nextPageUrl(String linkHeader, String base) {
            return linkUrl(linkHeader, base, "next");
        }

        private String linkUrl(String linkHeader, String base, String relation) {
            if (linkHeader == null || linkHeader.isBlank()) {
                return null;
            }
            int pos = linkHeader.indexOf("rel=\"" + relation + "\"");
            if (pos < 0) {
                pos = linkHeader.indexOf("rel=" + relation);
            }
            if (pos < 0) {
                return null;
            }
            int start = linkHeader.lastIndexOf('<', pos);
            int end = linkHeader.indexOf('>', start + 1);
            if (start < 0 || end <= start) {
                return null;
            }
            String url = linkHeader.substring(start + 1, end);
            try {
                return URI.create(base).resolve(url).toString();
            } catch (IllegalArgumentException e) {
                log.warn("Invalid registry pagination link: {}", url);
                return null;
            }
        }

    private HttpResponse<String> send(String url, Map<String, String> headers) throws IOException, InterruptedException {
        int maxAttempts = 4;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .GET();
            headers.forEach(builder::header);
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status != 429 && status != 500 && status != 502 && status != 503 && status != 504) {
                return response;
            }
            if (attempt == maxAttempts) {
                return response;
            }
            long delayMs = retryDelay(response, attempt);
            log.warn("Registry request {} returned {} (attempt {}/{}); retrying in {} ms",
                    url, status, attempt, maxAttempts, delayMs);
            Thread.sleep(delayMs);
        }
        throw new IOException("Registry request failed: " + url);
    }

    private long retryDelay(HttpResponse<String> response, int attempt) {
        String retryAfter = response.headers().firstValue("Retry-After").orElse("");
        try {
            long seconds = Long.parseLong(retryAfter.trim());
            return Math.min(seconds * 1000L, 30_000L);
        } catch (NumberFormatException ignored) {
            // Fall through to exponential backoff.
        }
        long delayMs = 1000L * (1L << (attempt - 1));
        return Math.min(delayMs, 20_000L);
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String encodeTag(String tag) {
        return URLEncoder.encode(tag, StandardCharsets.UTF_8).replace("+", "%20");
    }
}