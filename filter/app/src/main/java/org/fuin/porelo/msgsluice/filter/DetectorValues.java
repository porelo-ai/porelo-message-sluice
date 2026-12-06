package org.fuin.porelo.msgsluice.filter;

import java.util.Set;

/**
 * The detector keys' values, each validated when it is asked for, so a detector that is switched
 * off never has its other values checked.
 */
interface DetectorValues {

    boolean bool(String key) throws ConfigException;

    int positiveInt(String key) throws ConfigException;

    double nonNegativeDouble(String key) throws ConfigException;

    /** A number between 0 and 1. */
    double share(String key) throws ConfigException;

    /** The comma-separated values, stripped, without empty ones. */
    Set<String> list(String key);
}
