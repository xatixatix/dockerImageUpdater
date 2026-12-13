package com.adiossoftware.dockerbrowsermanager.service;

public record NewestImage(String tag, String digest, String source, String error) {

    public static NewestImage unknown(String error) {
        return new NewestImage(null, null, "unknown", error);
    }

    public boolean isKnown() {
        return tag != null && error == null;
    }
}