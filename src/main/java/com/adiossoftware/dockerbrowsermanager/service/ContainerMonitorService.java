package com.adiossoftware.dockerbrowsermanager.service;

import com.adiossoftware.dockerbrowsermanager.config.AppProperties;
import com.adiossoftware.dockerbrowsermanager.dto.ContainerItem;
import com.adiossoftware.dockerbrowsermanager.dto.ContainerResponse;
import com.adiossoftware.dockerbrowsermanager.dto.UpdateStatus;
import com.adiossoftware.dockerbrowsermanager.repository.SnapshotRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Service
public class ContainerMonitorService {

    private static final Logger log = LoggerFactory.getLogger(ContainerMonitorService.class);

    private static final Set<String> VERSION_ENV_KEYS = Set.of(
            "IMMICH_BUILD_IMAGE",
            "IMMICH_SOURCE_REF",
            "VERSION",
            "APP_VERSION",
            "IMAGE_VERSION",
            "RELEASE",
            "CONTAINER_VERSION"
    );

    private final DockerCliClient dockerCli;
    private final RegistryClients registryClient;
    private final SnapshotRepository repository;
    private final AppProperties properties;

    public ContainerMonitorService(
            DockerCliClient dockerCli,
            RegistryClients registryClient,
            SnapshotRepository repository,
            AppProperties properties) {
        this.dockerCli = dockerCli;
        this.registryClient = registryClient;
        this.repository = repository;
        this.properties = properties;
    }

    public ContainerResponse getContainers(boolean forceRefresh) {
        if (!forceRefresh) {
            Optional<ContainerResponse> cached = repository.findLatestCached(properties.cacheTtl());
            if (cached.isPresent()) {
                return cached.get();
            }
        }
        return refresh();
    }

    public synchronized ContainerResponse refresh() {
        OffsetDateTime checkedAt = OffsetDateTime.now();
        List<DockerCliClient.RawContainer> rawContainers = dockerCli.listRunningContainers();
        List<ContainerItem> items = rawContainers.stream()
                .map(container -> toItem(container))
                .toList();

        try {
            repository.saveSnapshots(checkedAt, items);
            repository.deleteOlderThan(Duration.ofHours(24));
        } catch (Exception e) {
            log.warn("Snapshot was not persisted: {}", e.getMessage());
        }

        return new ContainerResponse(items, checkedAt.toString(), "live", null);
    }

    @Scheduled(fixedDelayString = "${app.refresh-interval:30s}")
    public void scheduledRefresh() {
        try {
            refresh();
        } catch (Exception e) {
            log.error("Scheduled refresh failed", e);
        }
    }

    private ContainerItem toItem(DockerCliClient.RawContainer container) {
        List<String> tags = container.repoTags() == null ? List.of() : container.repoTags();
        String currentTag = tags.isEmpty() ? null : tagOf(tags.get(0));
        if (currentTag == null || "<none>".equals(currentTag)) {
            currentTag = tagOf(container.image());
        }
        if (currentTag == null) {
            currentTag = "<none>";
        }

        String currentDigest = matchingDigest(container.repoDigests(), container.image(), container.imageId());
                NewestImage newest = registryClient.findNewest(container.image());
                String configuredVersion = configuredVersion(container);
                String displayCurrentTag = resolveCurrentTag(currentTag, currentDigest, newest);
                if (isFloatingTag(currentTag) && configuredVersion != null) {
                    displayCurrentTag = sameStableVersion(configuredVersion, newest.tag())
                            ? newest.tag()
                            : configuredVersion;
                }

                return new ContainerItem(
                        container.id(),
                        container.name(),
                        container.image(),
                        displayCurrentTag,
                        currentDigest,
                        newest.tag(),
                        newest.digest(),
                        determineStatus(displayCurrentTag, currentDigest, configuredVersion, newest),
                container.status(),
                container.ports(),
                container.createdAt(),
                newest.error()
        );
    }

    private String tagOf(String imageReference) {
        if (imageReference == null || imageReference.isBlank()) {
            return null;
        }
        String value = imageReference;
        int at = value.indexOf('@');
        if (at >= 0) {
            value = value.substring(0, at);
        }
        int lastSlash = value.lastIndexOf('/');
        int lastColon = value.lastIndexOf(':');
        if (lastColon > lastSlash) {
            String tag = value.substring(lastColon + 1);
            return tag.isBlank() ? "latest" : tag;
        }
        return "latest";
    }

    private String matchingDigest(List<String> digests, String image, String imageId) {
        String fallback = (imageId != null && imageId.startsWith("sha256:")) ? imageId : null;
        if (digests == null || digests.isEmpty()) {
            return fallback;
        }
        String wanted = RegistryReference.parse(image).fullRepository();
        for (String digest : digests) {
            int at = digest.indexOf('@');
            if (at > 0 && digest.substring(0, at).equals(wanted)) {
                return digest.substring(at + 1);
            }
        }
        return fallback != null ? fallback : digests.get(0);
    }

    private String resolveCurrentTag(String currentTag, String currentDigest, NewestImage newest) {
            if (currentTag == null || currentDigest == null || newest == null || !newest.isKnown() || newest.tag() == null) {
                return currentTag;
            }
            if (Semver.parse(currentTag).isPresent()) {
                return currentTag;
            }
            return currentDigest.equals(newest.digest()) ? newest.tag() : currentTag;
        }

        private String configuredVersion(DockerCliClient.RawContainer container) {
            if (container.labels() != null) {
                for (String key : List.of("org.opencontainers.image.version", "version", "app.version")) {
                    String value = container.labels().get(key);
                    if (value != null && !value.isBlank()) {
                        return value.trim();
                    }
                }
            }
            if (container.env() != null) {
                for (String entry : container.env()) {
                    int eq = entry.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String key = entry.substring(0, eq).toUpperCase(Locale.ROOT);
                    String value = entry.substring(eq + 1).trim();
                    if (VERSION_ENV_KEYS.contains(key) && !value.isBlank()) {
                        return value;
                    }
                }
            }
            return null;
        }

        private boolean isFloatingTag(String tag) {
            return tag != null && !"<none>".equals(tag) && Semver.parse(tag).isEmpty();
        }

        private boolean sameStableVersion(String left, String right) {
            if (left == null || right == null || isPreRelease(left) || isPreRelease(right)) {
                return false;
            }
            Optional<Semver> leftVersion = Semver.parse(left);
            Optional<Semver> rightVersion = Semver.parse(right);
            return leftVersion.isPresent() && rightVersion.isPresent()
                    && leftVersion.get().equals(rightVersion.get());
        }

        private static boolean isPreRelease(String tag) {
            if (tag == null) {
                return false;
            }
            String value = tag.split("\\+", 2)[0];
            return value.indexOf('-') >= 0;
        }

        private UpdateStatus determineStatus(String currentTag, String currentDigest, String currentVersion, NewestImage newest) {
            if (newest == null || !newest.isKnown() || newest.tag() == null) {
                return UpdateStatus.UNKNOWN;
            }
            if ("<none>".equals(currentTag) && currentDigest == null && currentVersion == null) {
                return UpdateStatus.UNKNOWN;
            }
            if (currentVersion != null && sameStableVersion(currentVersion, newest.tag())) {
                return UpdateStatus.UP_TO_DATE;
            }
            if (currentDigest != null && newest.digest() != null) {
            return currentDigest.equals(newest.digest())
                    ? UpdateStatus.UP_TO_DATE
                    : UpdateStatus.UPDATE_AVAILABLE;
        }
        if (currentTag != null && newest.tag() != null) {
            return currentTag.equals(newest.tag())
                    ? UpdateStatus.UP_TO_DATE
                    : UpdateStatus.UPDATE_AVAILABLE;
        }
        return UpdateStatus.UNKNOWN;
    }
}