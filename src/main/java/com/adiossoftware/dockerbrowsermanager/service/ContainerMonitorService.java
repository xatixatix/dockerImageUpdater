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
import java.util.Optional;

@Service
public class ContainerMonitorService {

    private static final Logger log = LoggerFactory.getLogger(ContainerMonitorService.class);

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
        String displayCurrentTag = resolveCurrentTag(currentTag, currentDigest, newest);

        return new ContainerItem(
                container.id(),
                container.name(),
                container.image(),
                displayCurrentTag,
                currentDigest,
                newest.tag(),
                newest.digest(),
                determineStatus(displayCurrentTag, currentDigest, newest),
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

    private UpdateStatus determineStatus(String currentTag, String currentDigest, NewestImage newest) {
        if (newest == null || !newest.isKnown() || newest.tag() == null) {
            return UpdateStatus.UNKNOWN;
        }
        if ("<none>".equals(currentTag) && currentDigest == null) {
            return UpdateStatus.UNKNOWN;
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