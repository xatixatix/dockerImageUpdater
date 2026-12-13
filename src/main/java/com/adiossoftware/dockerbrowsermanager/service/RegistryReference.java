package com.adiossoftware.dockerbrowsermanager.service;

public record RegistryReference(String registry, String namespace, String repository, String tag) {

    public static RegistryReference parse(String image) {
        if (image == null || image.isBlank()) {
            return new RegistryReference(null, "", "", null);
        }
        String value = image.trim();
        int at = value.indexOf('@');
        if (at >= 0) {
            value = value.substring(0, at);
        }

        String tag = null;
        int lastSlash = value.lastIndexOf('/');
        int lastColon = value.lastIndexOf(':');
        if (lastColon > lastSlash) {
            tag = value.substring(lastColon + 1);
            value = value.substring(0, lastColon);
        }

        String registry = null;
        String path = value;
        int firstSlash = value.indexOf('/');
        if (firstSlash > 0) {
            String possibleRegistry = value.substring(0, firstSlash);
            if (possibleRegistry.contains(".") || possibleRegistry.contains(":") || possibleRegistry.equals("localhost")) {
                registry = possibleRegistry;
                path = value.substring(firstSlash + 1);
            }
        }

        String namespace;
        String repository;
        if (registry == null || registry.equals("docker.io") || registry.equals("index.docker.io")) {
            int firstPathSlash = path.indexOf('/');
            if (firstPathSlash > 0) {
                namespace = path.substring(0, firstPathSlash);
                repository = path.substring(firstPathSlash + 1);
            } else {
                namespace = "library";
                repository = path;
            }
        } else {
            namespace = "";
            repository = path;
        }
        return new RegistryReference(registry, namespace, repository, tag);
    }

    public boolean isDockerHub() {
        return registry == null || registry.equals("docker.io") || registry.equals("index.docker.io");
    }

    public String fullRepository() {
        if (isDockerHub()) {
            return namespace + "/" + repository;
        }
        return registry + "/" + repository;
    }
}