package com.adiossoftware.dockerbrowsermanager.dto;

public enum UpdateStatus {
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    SAME_VERSION_NEW_BUILD,
    NOT_IN_REGISTRY,
    UNKNOWN
}