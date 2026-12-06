package org.fuin.porelo.msgsluice.filter;

/** The configuration cannot be used. The filter does not start: it fails closed and loud. */
public final class ConfigException extends Exception {

    private static final long serialVersionUID = 1L;

    public ConfigException(final String message) {
        super(message);
    }

    /** An exception without a message still says what went wrong. */
    static String reason(final RuntimeException ex) {
        final String message = ex.getMessage();
        return message == null ? ex.getClass().getSimpleName() : message;
    }
}
