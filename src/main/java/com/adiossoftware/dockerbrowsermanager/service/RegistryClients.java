package com.adiossoftware.dockerbrowsermanager.service;

import org.springframework.stereotype.Component;

@Component
public class RegistryClients implements RegistryClient {

    private final DockerHubRegistryClient dockerHub;
    private final GenericRegistryClient generic;

    public RegistryClients(DockerHubRegistryClient dockerHub, GenericRegistryClient generic) {
        this.dockerHub = dockerHub;
        this.generic = generic;
    }

    @Override
    public NewestImage findNewest(String imageReference) {
        RegistryReference reference = RegistryReference.parse(imageReference);
        if (reference.isDockerHub()) {
            return dockerHub.findNewest(imageReference);
        }
        return generic.findNewest(imageReference);
    }

    @Override
    public void clearCache() {
        dockerHub.clearCache();
        generic.clearCache();
    }
}