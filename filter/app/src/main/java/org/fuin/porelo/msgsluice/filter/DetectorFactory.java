package org.fuin.porelo.msgsluice.filter;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.msgsluice.filter.detect.ContentDetector;
import org.fuin.porelo.msgsluice.filter.detect.CredentialDetector;
import org.fuin.porelo.msgsluice.filter.detect.DistributionDetector;
import org.fuin.porelo.msgsluice.filter.detect.EncodingSignatureDetector;
import org.fuin.porelo.msgsluice.filter.detect.EntropyDetector;
import org.fuin.porelo.msgsluice.filter.detect.LongTokenDetector;
import org.fuin.porelo.msgsluice.filter.detect.PersonalDataDetector;
import org.fuin.porelo.msgsluice.filter.detect.TokenShapeDetector;

/** Builds prose and code detectors from the detector keys' values. */
final class DetectorFactory {

    private DetectorFactory() {}

    static List<ContentDetector> buildDetectors(final DetectorValues settings)
            throws ConfigException {
        final List<ContentDetector> list = new ArrayList<>();
        if (settings.bool("detector.longToken.enabled")) {
            list.add(
                    new LongTokenDetector(
                            settings.positiveInt("detector.longToken.maxTokenLength")));
        }
        try {
            if (settings.bool("detector.tokenShape.enabled")) {
                list.add(
                        new TokenShapeDetector(
                                settings.share("detector.tokenShape.maxDigitUpperShare"),
                                settings.share("detector.tokenShape.minVowelShare"),
                                settings.share("detector.tokenShape.maxSymbolShare")));
            }
            if (settings.bool("detector.entropy.enabled")) {
                list.add(
                        new EntropyDetector(
                                settings.nonNegativeDouble("detector.entropy.threshold"),
                                settings.positiveInt("detector.entropy.windowSize"),
                                settings.positiveInt("detector.entropy.step"),
                                settings.positiveInt("detector.entropy.minLength")));
            }
            if (settings.bool("detector.distribution.enabled")) {
                list.add(
                        new DistributionDetector(
                                settings.positiveInt("detector.distribution.minLength"),
                                settings.nonNegativeDouble(
                                        "detector.distribution.maxChiSquarePerLetter"),
                                settings.share("detector.distribution.minWhitespaceShare")));
            }
            if (settings.bool("detector.signature.enabled")) {
                list.add(
                        new EncodingSignatureDetector(
                                settings.positiveInt("detector.signature.minLength")));
            }
            if (settings.bool("detector.credentials.enabled")) {
                list.add(new CredentialDetector(settings.list("detector.credentials.dummyValues")));
            }
            if (settings.bool("detector.personalData.enabled")) {
                list.add(
                        new PersonalDataDetector(
                                settings.list("detector.personalData.dummyValues")));
            }
        } catch (final IllegalArgumentException ex) {
            throw new ConfigException(ConfigException.reason(ex));
        }
        return List.copyOf(list);
    }

    /** A prose detector's {@code enabled} switches its code twin too. */
    static List<ContentDetector> buildCodeDetectors(final DetectorValues settings)
            throws ConfigException {
        final List<ContentDetector> list = new ArrayList<>();
        try {
            if (settings.bool("detector.longToken.enabled")) {
                list.add(
                        new LongTokenDetector(
                                settings.positiveInt("detector.longToken.code.maxTokenLength")));
            }
            if (settings.bool("detector.entropy.enabled")) {
                list.add(
                        new EntropyDetector(
                                settings.nonNegativeDouble("detector.entropy.code.threshold"),
                                settings.positiveInt("detector.entropy.code.windowSize"),
                                settings.positiveInt("detector.entropy.code.step"),
                                settings.positiveInt("detector.entropy.code.minLength")));
            }
            if (settings.bool("detector.signature.enabled")) {
                list.add(
                        EncodingSignatureDetector.forCode(
                                settings.positiveInt("detector.signature.code.minLength")));
            }
            if (settings.bool("detector.credentials.enabled")) {
                list.add(new CredentialDetector(settings.list("detector.credentials.dummyValues")));
            }
            if (settings.bool("detector.personalData.enabled")) {
                list.add(
                        new PersonalDataDetector(
                                settings.list("detector.personalData.dummyValues")));
            }
        } catch (final IllegalArgumentException ex) {
            throw new ConfigException(ConfigException.reason(ex));
        }
        return List.copyOf(list);
    }
}
