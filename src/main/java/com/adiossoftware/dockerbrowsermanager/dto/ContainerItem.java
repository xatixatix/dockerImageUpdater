package com.adiossoftware.dockerbrowsermanager.dto;

public record ContainerItem(
        String id,
        String name,
        String image,
        String currentTag,
        String currentDigest,
        String newestTag,
        String newestDigest,
        UpdateStatus updateStatus,
        String status,
        String ports,
        String createdAt,
        String registryNote
) {
}