package com.adiossoftware.dockerbrowsermanager.dto;

import java.util.List;

public record ContainerResponse(
        List<ContainerItem> containers,
        String checkedAt,
        String source,
        String message
) {
}