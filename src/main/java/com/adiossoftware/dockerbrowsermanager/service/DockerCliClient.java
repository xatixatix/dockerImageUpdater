package com.adiossoftware.dockerbrowsermanager.service;

import com.adiossoftware.dockerbrowsermanager.config.AppProperties;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class DockerCliClient {

    private record PsEntry(
            String ID,
            String Image,
            String Command,
            String CreatedAt,
            String RunningFor,
            String Ports,
            String Status,
            String Names
    ) {
    }

    private record InspectContainer(
            String Id,
            String Name,
            String Image,
            Config Config,
            List<String> RepoTags,
            List<String> RepoDigests,
            State State
    ) {
        record Config(String Image, List<String> Env, Map<String, String> Labels, List<String> Entrypoint, List<String> Cmd) {
        }

        record State(String Status) {
        }
    }

    public record RawContainer(
            String id,
            String name,
            String image,
            String imageId,
            List<String> repoTags,
            List<String> repoDigests,
            List<String> env,
            Map<String, String> labels,
            List<String> entrypoint,
            List<String> cmd,
            String status,
            String ports,
            String createdAt
    ) {
    }

    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public DockerCliClient(AppProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public List<RawContainer> listRunningContainers() {
        String psOutput = run(properties.dockerPath(), "ps", "--format", "{{json .}}");
        if (psOutput.isBlank()) {
            return List.of();
        }

        List<PsEntry> entries = new ArrayList<>();
        for (String line : psOutput.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                entries.add(objectMapper.readValue(line, PsEntry.class));
            } catch (RuntimeException e) {
                throw new IllegalStateException("Unable to parse docker ps output: " + line, e);
            }
        }
        if (entries.isEmpty()) {
            return List.of();
        }

        String[] ids = entries.stream().map(PsEntry::ID).toArray(String[]::new);
        List<String> inspectCommand = new ArrayList<>();
        inspectCommand.add(properties.dockerPath());
        inspectCommand.add("inspect");
        inspectCommand.addAll(List.of(ids));
        String inspectOutput = run(inspectCommand.toArray(String[]::new));
        InspectContainer[] inspected;
        try {
            inspected = objectMapper.readValue(inspectOutput, InspectContainer[].class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("Unable to parse docker inspect output", e);
        }

        Map<String, InspectContainer> byId = new HashMap<>();
        for (InspectContainer container : inspected) {
            byId.put(container.Id(), container);
        }

        List<RawContainer> result = new ArrayList<>();
        for (PsEntry entry : entries) {
            InspectContainer info = byId.get(entry.ID());
            if (info == null) {
                for (InspectContainer candidate : inspected) {
                    if (candidate.Id().startsWith(entry.ID())) {
                        info = candidate;
                        break;
                    }
                }
            }
            if (info == null) {
                continue;
            }

            String image = info.Config() != null && info.Config().Image() != null
                    ? info.Config().Image()
                    : entry.Image();
            String name = info.Name() != null ? info.Name().replaceFirst("^/", "") : entry.Names();
            String status = entry.Status() != null
                    ? entry.Status()
                    : info.State() != null ? info.State().Status() : null;

            result.add(new RawContainer(
                    info.Id(),
                    name,
                    image,
                    info.Image(),
                    info.RepoTags(),
                    info.RepoDigests(),
                    info.Config() != null ? info.Config().Env() : null,
                    info.Config() != null ? info.Config().Labels() : null,
                    info.Config() != null ? info.Config().Entrypoint() : null,
                    info.Config() != null ? info.Config().Cmd() : null,
                    status,
                    entry.Ports(),
                    entry.CreatedAt()
            ));
        }
        return result;
    }

    String tryRun(String... command) {
        ProcessBuilder builder = new ProcessBuilder(command);
        try {
            Process process = builder.start();
            StringBuilder stdout = new StringBuilder();
            StringBuilder stderr = new StringBuilder();
            Thread outThread = new Thread(() -> drain(process.getInputStream(), stdout));
            Thread errThread = new Thread(() -> drain(process.getErrorStream(), stderr));
            outThread.start();
            errThread.start();

            if (!process.waitFor(properties.versionProbeTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                return null;
            }
            outThread.join(1_000);
            errThread.join(1_000);

            return process.exitValue() == 0 ? stdout.toString().trim() : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private String run(String... command) {
        ProcessBuilder builder = new ProcessBuilder(command);
        try {
            Process process = builder.start();
            StringBuilder stdout = new StringBuilder();
            StringBuilder stderr = new StringBuilder();
            Thread outThread = new Thread(() -> drain(process.getInputStream(), stdout));
            Thread errThread = new Thread(() -> drain(process.getErrorStream(), stderr));
            outThread.start();
            errThread.start();

            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Command timed out: " + String.join(" ", command));
            }
            outThread.join(5_000);
            errThread.join(5_000);

            if (process.exitValue() != 0) {
                throw new IllegalStateException("Command failed with exit code "
                        + process.exitValue() + ": " + String.join(" ", command)
                        + " :: " + stderr);
            }
            return stdout.toString().trim();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to execute '" + command[0]
                    + "'. Is Docker installed and running?", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while running " + String.join(" ", command), e);
        }
    }

    private void drain(InputStream inputStream, StringBuilder target) {
        try (InputStream stream = inputStream) {
            target.append(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // The exit code is the authoritative signal.
        }
    }
}