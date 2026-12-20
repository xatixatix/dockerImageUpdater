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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final Pattern VERSION_PATTERN = Pattern.compile(
                "(?<![A-Za-z0-9._])[vV]?(\\d{1,4}\\.\\d{1,2}\\.\\d+(?:-[0-9A-Za-z.-]+)?)(?![A-Za-z0-9.-])"
        );

        private static final Pattern BASE_VERSION_PATTERN = Pattern.compile(
                "^[vV]?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?"
        );

        private static final Set<String> IMAGE_VARIANT_SUFFIXES = Set.of(
                "alpine", "debian", "bookworm", "trixie", "slim", "windowsservercore",
                "jammy", "noble", "focal", "bionic", "lts", "runtime", "builder", "upgrade"
        );

        private record Version(int major, int minor, int patch) {
            static Version parse(String tag) {
                if (tag == null) {
                    return null;
                }
                Matcher matcher = BASE_VERSION_PATTERN.matcher(tag.split("\\+", 2)[0].trim());
                if (!matcher.find()) {
                    return null;
                }
                int major = Integer.parseInt(matcher.group(1));
                int minor = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
                int patch = matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3));
                return new Version(major, minor, patch);
            }
        }

    private final DockerCliClient dockerCli;
    private final RegistryClients registryClient;
    private final SnapshotRepository repository;
    private final AppProperties properties;
    private final UpdateNotificationService notificationService;
    private final Map<String, ProbeCache> probeCache = new ConcurrentHashMap<>();

    private record ProbeCache(String version, OffsetDateTime attemptedAt) {
    }

    public ContainerMonitorService(
            DockerCliClient dockerCli,
            RegistryClients registryClient,
            SnapshotRepository repository,
            AppProperties properties,
            UpdateNotificationService notificationService) {
        this.dockerCli = dockerCli;
        this.registryClient = registryClient;
        this.repository = repository;
        this.properties = properties;
        this.notificationService = notificationService;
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

    public ContainerResponse refresh() {
        return refresh(false, false);
    }

    public ContainerResponse checkNow() {
        // Manual checks bypass the "repository not found" suppression for every registry.
        log.info("Manual update check starting");
        registryClient.clearCache();
        ContainerResponse response = refresh(true, false);
        log.info("Manual update check finished");
        return response;
    }

    private synchronized ContainerResponse refresh(boolean notifyNewUpdates) {
        return refresh(notifyNewUpdates, false);
    }

    private synchronized ContainerResponse refresh(boolean notifyNewUpdates, boolean clearRegistryCache) {
        if (clearRegistryCache) {
            registryClient.clearCache();
        }

        OffsetDateTime checkedAt = OffsetDateTime.now();
        List<DockerCliClient.RawContainer> rawContainers = dockerCli.listRunningContainers();
        List<ContainerItem> items = rawContainers.stream()
                .map(this::toItem)
                .toList();

        try {
            repository.saveSnapshots(checkedAt, items);
            repository.deleteOlderThan(Duration.ofHours(24));
        } catch (Exception e) {
            log.warn("Snapshot was not persisted: {}", e.getMessage());
        }

        if (notifyNewUpdates) {
            try {
                notificationService.notifyNewUpdates(items);
            } catch (Exception e) {
                log.error("Update notification failed", e);
            }
        }

        return new ContainerResponse(items, checkedAt.toString(), "live", null);
    }

    @Scheduled(fixedDelayString = "${app.refresh-interval:30s}")
    public void scheduledRefresh() {
        try {
            refresh(false);
        } catch (Exception e) {
            log.error("Scheduled refresh failed", e);
        }
    }

    @Scheduled(fixedDelayString = "${app.scan-interval:24h}", initialDelayString = "0")
    public void scheduledScan() {
        log.info("Scheduled 24h scan starting");
        try {
            refreshForScan();
            log.info("Scheduled 24h scan finished");
        } catch (Exception e) {
            log.error("Scheduled version scan failed", e);
        }
    }

    private ContainerResponse refreshForScan() {
        // The 24h scan retries Docker Hub, but leaves generic-registry
        // "not found" suppressions in place until a manual check/restart.
        registryClient.prepareScan();
        return refresh(true, false);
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

        String currentVersion = configuredVersion(container);
                if (isFloatingTag(currentTag) && properties.probeFloatingTagVersions()
                        && (currentVersion == null || currentVersion.equals(currentTag))) {
                    String probed = probedVersion(container);
                    if (probed != null) {
                        currentVersion = probed;
                    }
                }

        String displayCurrentTag = resolveCurrentTag(currentTag, currentDigest, newest);
        if (isFloatingTag(currentTag) && currentVersion != null) {
            displayCurrentTag = sameStableVersion(currentVersion, newest.tag())
                    ? newest.tag()
                    : currentVersion;
        }

        return new ContainerItem(
                container.id(),
                container.name(),
                container.image(),
                displayCurrentTag,
                currentDigest,
                newest.tag(),
                newest.digest(),
                determineStatus(displayCurrentTag, currentDigest, currentVersion, newest),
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

    private String probedVersion(DockerCliClient.RawContainer container) {
        List<String> command = versionCommand(container);
        if (command == null) {
            return null;
        }
        String key = container.id() + ":" + (container.imageId() == null ? container.image() : container.imageId());
        ProbeCache cached = probeCache.get(key);
        OffsetDateTime now = OffsetDateTime.now();
        if (cached != null) {
            if (cached.version() != null || now.isBefore(cached.attemptedAt().plusMinutes(5))) {
                return cached.version();
            }
        }

        String output = dockerCli.tryRun(execCommand(container, command).toArray(String[]::new));
        String version = parseVersion(output);
        probeCache.put(key, new ProbeCache(version, now));
        if (version != null) {
            log.debug("Probed version {} for container {} ({})", version, container.name(), container.image());
        }
        return version;
    }

    private List<String> versionCommand(DockerCliClient.RawContainer container) {
        String binary = probeBinary(container.entrypoint());
        if (binary == null) {
            String cmdBinary = probeBinary(container.cmd());
            if (cmdBinary != null && cmdBinary.contains("/")) {
                binary = cmdBinary;
            }
        }
        return binary == null ? null : List.of(binary, "--version");
    }

    private List<String> execCommand(DockerCliClient.RawContainer container, List<String> command) {
        if (command == null) {
            return null;
        }
        List<String> exec = new ArrayList<>();
        exec.add(properties.dockerPath());
        exec.add("exec");
        exec.add(container.id());
        exec.addAll(command);
        return exec;
    }

    private String probeBinary(List<String> command) {
        if (command == null || command.isEmpty()) {
            return null;
        }
        String candidate = command.get(0);
        return isProbeable(candidate) ? candidate : null;
    }

    private boolean isProbeable(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String name = candidate.substring(candidate.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (Set.of("sh", "bash", "dash", "zsh", "env", "busybox", "tini", "dumb-init").contains(name)) {
            return false;
        }
        return !candidate.endsWith(".sh") && !candidate.endsWith(".bash") && !candidate.endsWith(".zsh");
    }

    private String parseVersion(String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher matcher = VERSION_PATTERN.matcher(output);
        return matcher.find() ? matcher.group(1) : null;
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

        private static boolean hasPreRelease(String tag) {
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

        private UpdateStatus determineStatus(String currentTag, String currentDigest, String currentVersion, NewestImage newest) {
            if (newest == null || !newest.isKnown() || newest.tag() == null) {
                return isRepositoryNotFound(newest == null ? null : newest.error())
                        ? UpdateStatus.NOT_IN_REGISTRY
                        : UpdateStatus.UNKNOWN;
            }
            if ("<none>".equals(currentTag) && currentDigest == null && currentVersion == null) {
                return UpdateStatus.UNKNOWN;
            }

            String detectedVersion = currentVersion != null ? currentVersion : currentTag;
            if (detectedVersion != null && sameVersion(detectedVersion, newest.tag())) {
                if (currentDigest != null && newest.digest() != null
                        && !currentDigest.equals(newest.digest())) {
                    return UpdateStatus.SAME_VERSION_NEW_BUILD;
                }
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

        private boolean sameVersion(String left, String right) {
            return sameStableVersion(left, right) || sameBaseVersion(left, right);
        }

        private boolean sameBaseVersion(String left, String right) {
                if (hasPreRelease(left) || hasPreRelease(right)) {
                    return false;
                }
            Version leftVersion = Version.parse(left);
            Version rightVersion = Version.parse(right);
            return leftVersion != null && leftVersion.equals(rightVersion);
        }

        private boolean isRepositoryNotFound(String error) {
            return error != null && error.contains("repository not found");
        }
    }