package io.github.huoyucat.distributedsky.common;

public enum ComponentKind {
    CHUNK("region"),
    ENTITY("entities"),
    POI("poi");

    private final String storageDirectory;

    ComponentKind(String storageDirectory) {
        this.storageDirectory = storageDirectory;
    }

    public String storageDirectory() {
        return storageDirectory;
    }
}
