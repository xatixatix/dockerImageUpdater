package com.adiossoftware.dockerbrowsermanager.service;

import java.util.Optional;

final class Semver implements Comparable<Semver> {

    private final int major;
    private final int minor;
    private final int patch;

    private Semver(int major, int minor, int patch) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }

    static Optional<Semver> parse(String tag) {
        if (tag == null) {
            return Optional.empty();
        }
        String value = tag.split("\\+", 2)[0];
        int dash = value.indexOf('-');
        if (dash >= 0) {
            value = value.substring(0, dash);
        }
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1);
        }
        String[] parts = value.split("\\.");
        if (parts.length < 1 || parts.length > 3) {
            return Optional.empty();
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length >= 2 ? Integer.parseInt(parts[1]) : 0;
            int patch = parts.length == 3 ? Integer.parseInt(parts[2]) : 0;
            return Optional.of(new Semver(major, minor, patch));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    @Override
    public int compareTo(Semver other) {
        int result = Integer.compare(major, other.major);
        if (result != 0) {
            return result;
        }
        result = Integer.compare(minor, other.minor);
        if (result != 0) {
            return result;
        }
        return Integer.compare(patch, other.patch);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof Semver semver)) {
            return false;
        }
        return major == semver.major && minor == semver.minor && patch == semver.patch;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(major, minor, patch);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }

    String full() {
        return major + "." + minor + "." + patch;
    }

    String base() {
        return major + "." + minor;
    }
}