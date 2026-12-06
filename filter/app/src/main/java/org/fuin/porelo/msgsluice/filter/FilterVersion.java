package org.fuin.porelo.msgsluice.filter;

/** The version this build carries. */
final class FilterVersion {

    private FilterVersion() {}

    /**
     * The version this build carries, or {@code development} when run from classes rather than a
     * jar.
     */
    static String version() {
        final String version = FilterVersion.class.getPackage().getImplementationVersion();
        return version == null ? "development" : version;
    }
}
