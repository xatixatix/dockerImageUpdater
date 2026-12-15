package com.adiossoftware.dockerbrowsermanager.service;

public interface RegistryClient {

    NewestImage findNewest(String imageReference);

    void clearValueCaches();

    void clearCache();
}