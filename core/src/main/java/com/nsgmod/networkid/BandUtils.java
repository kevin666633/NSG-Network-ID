package com.nsgmod.networkid;

/**
 * Pure-Java 3GPP TS 38.104 / TS 36.101 validation, frequency conversion, and spectrum overlap utilities.
 */
public final class BandUtils {

    public static final int NR_PCI_MIN = 0;
    public static final int NR_PCI_MAX = 1007;
    public static final int LTE_PCI_MIN = 0;
    public static final int LTE_PCI_MAX = 503;
    public static final int NR_ARFCN_MIN = 0;
    public static final int NR_ARFCN_MAX = 3279165;
    public static final int LTE_EARFCN_MIN = 0;
    public static final int LTE_EARFCN_MAX = 262143;

    public enum FreqRange {
        ANY,
        FR1,
        FR2,
        UNKNOWN
    }

    private BandUtils() {}

    public static boolean isValidNrPci(Integer pci) {
        return pci != null && pci >= NR_PCI_MIN && pci <= NR_PCI_MAX;
    }

    public static boolean isValidLtePci(Integer pci) {
        return pci != null && pci >= LTE_PCI_MIN && pci <= LTE_PCI_MAX;
    }

    public static boolean isValidNrArfcn(Integer arfcn) {
        return arfcn != null && arfcn >= NR_ARFCN_MIN && arfcn <= NR_ARFCN_MAX;
    }

    public static boolean isValidLteEarfcn(Integer earfcn) {
        return earfcn != null && earfcn >= LTE_EARFCN_MIN && earfcn <= LTE_EARFCN_MAX;
    }

    public static FreqRange freqRangeFromNrBand(Integer band) {
        if (band == null || band <= 0) return FreqRange.UNKNOWN;
        if (band >= 1 && band <= 105) return FreqRange.FR1;
        if (band >= 257 && band <= 263) return FreqRange.FR2;
        return FreqRange.UNKNOWN;
    }

    public static FreqRange freqRangeFromNrArfcn(Integer arfcn) {
        if (!isValidNrArfcn(arfcn)) return FreqRange.UNKNOWN;
        // 3GPP TS 38.104: FR1 <= 7125 MHz (ARFCN 875000), FR2 >= 24250 MHz (ARFCN 2016667)
        if (arfcn <= 875000) return FreqRange.FR1;
        if (arfcn >= 2016667) return FreqRange.FR2;
        return FreqRange.UNKNOWN;
    }

    /**
     * Resolves reliable serving frequency range. Returns UNKNOWN if missing or if band and ARFCN contradict.
     */
    public static FreqRange resolveServingFreqRange(Integer servingBand, Integer servingArfcn) {
        FreqRange fromBand = freqRangeFromNrBand(servingBand);
        FreqRange fromArfcn = freqRangeFromNrArfcn(servingArfcn);
        if (fromBand != FreqRange.UNKNOWN && fromArfcn != FreqRange.UNKNOWN) {
            return fromBand == fromArfcn ? fromBand : FreqRange.UNKNOWN;
        }
        return fromBand != FreqRange.UNKNOWN ? fromBand : fromArfcn;
    }

    /**
     * Converts NR-ARFCN to DL center/SSB frequency in MHz per 3GPP TS 38.104 Table 5.4.2.1-1.
     */
    public static Double nrArfcnToFreqMhz(Integer arfcn) {
        if (!isValidNrArfcn(arfcn)) return null;
        int n = arfcn;
        if (n < 600000) {
            return 0.005 * n;
        }
        if (n < 2016667) {
            return 3000.0 + 0.015 * (n - 600000);
        }
        return 24250.08 + 0.060 * (n - 2016667);
    }

    /**
     * Converts common LTE DL EARFCN to center frequency in MHz per 3GPP TS 36.101 Table 5.7.3-1.
     * Supports EARFCN 0 (Band 1 2110.0 MHz). Returns null for unmapped EARFCN ranges.
     */
    public static Double lteEarfcnToFreqMhz(Integer earfcn) {
        if (!isValidLteEarfcn(earfcn)) return null;
        int n = earfcn;
        if (n <= 599) return 2110.0 + 0.1 * n;                     // B1
        if (n <= 1199) return 1930.0 + 0.1 * (n - 600);            // B2
        if (n >= 1200 && n <= 1949) return 1805.0 + 0.1 * (n - 1200); // B3
        if (n >= 1950 && n <= 2399) return 2110.0 + 0.1 * (n - 1950); // B4
        if (n >= 2400 && n <= 2649) return 869.0 + 0.1 * (n - 2400);  // B5
        if (n >= 2750 && n <= 3449) return 2620.0 + 0.1 * (n - 2750); // B7
        if (n >= 3450 && n <= 3799) return 925.0 + 0.1 * (n - 3450);  // B8
        if (n >= 4750 && n <= 4949) return 1475.9 + 0.1 * (n - 4750); // B11
        if (n >= 5010 && n <= 5179) return 729.0 + 0.1 * (n - 5010);  // B12
        if (n >= 5180 && n <= 5279) return 746.0 + 0.1 * (n - 5180);  // B13
        if (n >= 5730 && n <= 5849) return 734.0 + 0.1 * (n - 5730);  // B17
        if (n >= 5850 && n <= 5999) return 860.0 + 0.1 * (n - 5850);  // B18
        if (n >= 6000 && n <= 6149) return 875.0 + 0.1 * (n - 6000);  // B19
        if (n >= 6150 && n <= 6449) return 791.0 + 0.1 * (n - 6150);  // B20
        if (n >= 8690 && n <= 9039) return 859.0 + 0.1 * (n - 8690);  // B26
        if (n >= 9210 && n <= 9659) return 758.0 + 0.1 * (n - 9210);  // B28
        if (n >= 36200 && n <= 36349) return 2010.0 + 0.1 * (n - 36200); // B34
        if (n >= 37750 && n <= 38249) return 2570.0 + 0.1 * (n - 37750); // B38
        if (n >= 38250 && n <= 38649) return 1880.0 + 0.1 * (n - 38250); // B39
        if (n >= 38650 && n <= 39649) return 2300.0 + 0.1 * (n - 38650); // B40
        if (n >= 39650 && n <= 41589) return 2496.0 + 0.1 * (n - 39650); // B41
        if (n >= 41590 && n <= 43589) return 3400.0 + 0.1 * (n - 41590); // B42
        if (n >= 66436 && n <= 67335) return 2110.0 + 0.1 * (n - 66436); // B66
        return null;
    }

    /**
     * Checks whether two NR-ARFCNs plausibly represent the same serving carrier (e.g. SSB vs PointA/center)
     * across differing NR rasters, rejecting distinct carriers/bands.
     */
    public static boolean isSameNrCarrier(Integer arfcnA, Integer arfcnB) {
        if (!isValidNrArfcn(arfcnA) || !isValidNrArfcn(arfcnB)) return false;
        if (arfcnA.equals(arfcnB)) return true;
        FreqRange ra = freqRangeFromNrArfcn(arfcnA);
        FreqRange rb = freqRangeFromNrArfcn(arfcnB);
        if (ra != FreqRange.UNKNOWN && rb != FreqRange.UNKNOWN && ra != rb) {
            return false;
        }
        Double fa = nrArfcnToFreqMhz(arfcnA);
        Double fb = nrArfcnToFreqMhz(arfcnB);
        if (fa == null || fb == null) return false;
        double diffMhz = Math.abs(fa - fb);
        double maxDiffMhz = (ra == FreqRange.FR2 || rb == FreqRange.FR2) ? 210.0 : 55.0;
        return diffMhz <= maxDiffMhz;
    }

    /**
     * Verifies actual RF spectrum overlap between an NR cell and an LTE cell for DSS cross-checking.
     */
    public static boolean isSpectrumOverlapping(Integer nrArfcn, Integer lteEarfcn) {
        Double nrMhz = nrArfcnToFreqMhz(nrArfcn);
        Double lteMhz = lteEarfcnToFreqMhz(lteEarfcn);
        if (nrMhz == null || lteMhz == null) return false;
        return Math.abs(nrMhz - lteMhz) <= 25.0;
    }
}
