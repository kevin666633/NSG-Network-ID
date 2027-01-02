package com.nsgmod.networkid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared domain models for parsed signaling scopes, evidence provenance, scoring breakdown,
 * cell role views, and network capabilities.
 */
public final class SignalingModels {

    private SignalingModels() {}

    public enum Direction {
        DOWNLINK,
        UPLINK,
        UNKNOWN
    }

    public enum CellGroupType {
        MCG,
        SCG,
        UNKNOWN
    }

    public enum CellRole {
        PCELL,
        PSCELL,
        SCELL,
        LTE_PCELL,
        UNKNOWN
    }

    public enum ConfidenceLevel {
        CONFIRMED("已确认"),
        SUSPECTED("疑似"),
        CONFLICT("冲突/并列"),
        UNKNOWN("未识别");

        public final String label;

        ConfidenceLevel(String label) {
            this.label = label;
        }
    }

    public enum CompletenessState {
        COMPLETE("信令完整"),
        COLLECTING("采集中"),
        INCOMPLETE("信令不全"),
        TRUNCATED("信令截断"),
        NO_SIGNAL("等待信令");

        public final String label;

        CompletenessState(String label) {
            this.label = label;
        }
    }

    public enum AttributionStatus {
        EXACT,
        TARGET,
        HOPPING_CANDIDATE,
        FALLBACK_WINDOW,
        CONFLICT_ISOLATED,
        UNATTRIBUTED
    }

    /** 7-slot BetaOffsets tuple in fixed order: ACK1/2/3, CSI-Part1-1/2, CSI-Part2-1/2. */
    public static final class BetaOffsetGroup {
        public final Integer[] values = new Integer[7];
        public final String sourceKind;
        public final String bwpScope;
        public final String msgType;
        public final Direction direction;

        public BetaOffsetGroup(String sourceKind, String bwpScope, String msgType, Direction direction) {
            this.sourceKind = sourceKind == null ? "default" : sourceKind;
            this.bwpScope = bwpScope == null ? "MCG:BWP0" : bwpScope;
            this.msgType = msgType == null ? "未知" : msgType;
            this.direction = direction == null ? Direction.UNKNOWN : direction;
        }

        public BetaOffsetGroup copy() {
            BetaOffsetGroup c = new BetaOffsetGroup(sourceKind, bwpScope, msgType, direction);
            System.arraycopy(values, 0, c.values, 0, values.length);
            return c;
        }

        public String formatValues() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < values.length; i++) {
                if (i > 0) sb.append('/');
                sb.append(values[i] != null ? values[i] : "-");
            }
            return sb.toString();
        }
    }

    public static final class BwpPucchConfig {
        public CellGroupType group = CellGroupType.MCG;
        public int bwpId;
        public boolean initialBwp;
        public Integer[] deltaF; // len 5: f0..f4, null = omitted (NOT 0!)
        public boolean hasPucchConfig;
        public boolean hasPucchPowerControl;
        public final Map<Integer, Set<Integer>> resourceSets = new LinkedHashMap<>();
        public final Set<Integer> srResources = new LinkedHashSet<>();
        public String sourceMsgType;
        public Direction sourceDirection = Direction.UNKNOWN;
        public long sourceMsgKey = -1L;

        public String scopeLabel() {
            return group.name() + (initialBwp ? ":initialUL" : (":ulBWP#" + bwpId));
        }

        public BwpPucchConfig copy() {
            BwpPucchConfig c = new BwpPucchConfig();
            c.group = group;
            c.bwpId = bwpId;
            c.initialBwp = initialBwp;
            if (deltaF != null) {
                c.deltaF = new Integer[5];
                System.arraycopy(deltaF, 0, c.deltaF, 0, 5);
            }
            c.hasPucchConfig = hasPucchConfig;
            c.hasPucchPowerControl = hasPucchPowerControl;
            for (Map.Entry<Integer, Set<Integer>> e : resourceSets.entrySet()) {
                c.resourceSets.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
            }
            c.srResources.addAll(srResources);
            c.sourceMsgType = sourceMsgType;
            c.sourceDirection = sourceDirection;
            c.sourceMsgKey = sourceMsgKey;
            return c;
        }
    }

    public static final class BwpPuschConfig {
        public CellGroupType group = CellGroupType.MCG;
        public int bwpId;
        public boolean initialBwp;
        public final Set<String> alphas = new LinkedHashSet<>();
        public Boolean tpcAccumulationDisabled;
        public final List<BetaOffsetGroup> betaGroups = new ArrayList<>();
        public boolean ul1024Qam;
        public String sourceMsgType;
        public Direction sourceDirection = Direction.UNKNOWN;
        public long sourceMsgKey = -1L;

        public String scopeLabel() {
            return group.name() + (initialBwp ? ":initialUL" : (":ulBWP#" + bwpId));
        }
    }

    public static final class BwpPdschConfig {
        public CellGroupType group = CellGroupType.MCG;
        public int bwpId;
        public boolean initialBwp;
        public boolean hasDmrsType2Len2;
        public boolean dl1024Qam;
        public final Set<Integer> zpCsiRsAddIds = new LinkedHashSet<>();
        public final Set<Integer> zpCsiRsReleaseIds = new LinkedHashSet<>();
        public final Set<Integer> pdcchScramblingIds = new LinkedHashSet<>();
        public String sourceMsgType;
        public Direction sourceDirection = Direction.UNKNOWN;
        public long sourceMsgKey = -1L;

        public String scopeLabel() {
            return group.name() + (initialBwp ? ":initialDL" : (":dlBWP#" + bwpId));
        }
    }

    public static final class SrsResourceEntry {
        public final CellGroupType group;
        public final int bwpId;
        public final int resourceId;
        public final boolean comb2;
        public final boolean startPosition4;
        public final boolean sequenceId0;

        public SrsResourceEntry(CellGroupType group, int bwpId, int resourceId,
                                boolean comb2, boolean startPosition4, boolean sequenceId0) {
            this.group = group == null ? CellGroupType.MCG : group;
            this.bwpId = bwpId;
            this.resourceId = resourceId;
            this.comb2 = comb2;
            this.startPosition4 = startPosition4;
            this.sequenceId0 = sequenceId0;
        }
    }

    public static final class NzpCsiRsEntry {
        public final CellGroupType group;
        public final int resourceId;
        public final Integer scramblingId;
        public final boolean released;

        public NzpCsiRsEntry(CellGroupType group, int resourceId, Integer scramblingId, boolean released) {
            this.group = group == null ? CellGroupType.MCG : group;
            this.resourceId = resourceId;
            this.scramblingId = scramblingId;
            this.released = released;
        }
    }

    public static final class MacConfigSlice {
        public CellGroupType group = CellGroupType.MCG;
        public String srProhibitTimer;
        public String retxBsrTimer;
        public String phrPeriodicTimer;
        public String phrProhibitTimer;
        public String phrTxPowerFactorChange;
        public String phrModeOtherCg;
        public String sourceMsgType;
        public Direction sourceDirection = Direction.UNKNOWN;
        public long sourceMsgKey = -1L;
    }

    public static final class SCellDelta {
        public CellGroupType group = CellGroupType.MCG;
        public int sCellIndex;
        public boolean release;
        public Integer physCellId;
        public Integer ssbArfcn;
        public Boolean lteCrsSetup; // true=setup, false=release, null=unchanged
        public final Set<Integer> pdcchScramblingIds = new LinkedHashSet<>();
        public boolean dl1024Qam;
        public String tddSlotPattern;
        public boolean hasPuschAlpha1;
        public boolean hasPuschAlpha07;
        public String sourceMsgType;
        public long sourceMsgKey = -1L;
    }

    public static final class TddInfo {
        public final int scsKhz;
        public final String ratio;
        public final String detail;
        public final String explanation;

        public TddInfo(int scsKhz, String ratio, String detail, String explanation) {
            this.scsKhz = scsKhz;
            this.ratio = ratio;
            this.detail = detail;
            this.explanation = explanation;
        }
    }

    public static final class RedCapInfo {
        public final boolean configured;
        public final String bar1Rx;
        public final String bar2Rx;
        public final String barSingle;
        public final String status;

        public RedCapInfo(boolean configured, String bar1Rx, String bar2Rx, String barSingle, String status) {
            this.configured = configured;
            this.bar1Rx = bar1Rx;
            this.bar2Rx = bar2Rx;
            this.barSingle = barSingle;
            this.status = status;
        }
    }

    public static final class EvidenceItem {
        public final String ruleId;
        public final String ruleVersion;
        public final String vendor;
        public final String group;
        public final int rawHalfPoints;
        public final int effectiveHalfPoints;
        public final String noteOrSuppression;
        public final String summary;
        public final String fieldValues;
        public final String msgType;
        public final Direction direction;
        public final long msgKey;
        public final CellRole cellRole;
        public final String bwpScope;

        public EvidenceItem(String ruleId, String ruleVersion, String vendor, String group,
                            int rawHalfPoints, int effectiveHalfPoints, String noteOrSuppression,
                            String summary, String fieldValues, String msgType, Direction direction,
                            long msgKey, CellRole cellRole, String bwpScope) {
            this.ruleId = ruleId;
            this.ruleVersion = ruleVersion;
            this.vendor = vendor;
            this.group = group;
            this.rawHalfPoints = rawHalfPoints;
            this.effectiveHalfPoints = effectiveHalfPoints;
            this.noteOrSuppression = noteOrSuppression;
            this.summary = summary;
            this.fieldValues = fieldValues;
            this.msgType = msgType == null ? "未知" : msgType;
            this.direction = direction == null ? Direction.UNKNOWN : direction;
            this.msgKey = msgKey;
            this.cellRole = cellRole == null ? CellRole.UNKNOWN : cellRole;
            this.bwpScope = bwpScope == null ? "-" : bwpScope;
        }

        public static String formatPoints(int halfPoints) {
            if ((halfPoints & 1) == 0) {
                return Integer.toString(halfPoints / 2);
            }
            return String.format(java.util.Locale.US, "%.1f", halfPoints / 2.0);
        }

        public String formatCompactEvidenceLine() {
            return summary;
        }

        public String formatDetailedAuditLine() {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(ruleId).append(" | ").append(group).append("] ");
            sb.append(summary);
            sb.append(" (raw=").append(formatPoints(rawHalfPoints))
                    .append(", eff=").append(formatPoints(effectiveHalfPoints)).append(")");
            sb.append(" | 值:").append(fieldValues == null || fieldValues.isEmpty() ? "-" : fieldValues);
            sb.append(" | 来源:").append(msgType);
            if (direction != Direction.UNKNOWN) sb.append('/').append(direction.name());
            if (msgKey >= 0) sb.append('#').append(msgKey);
            sb.append(" | 角色:").append(cellRole.name());
            if (bwpScope != null && !bwpScope.isEmpty() && !"-".equals(bwpScope)) {
                sb.append(" | 作用域:").append(bwpScope);
            }
            if (noteOrSuppression != null && !noteOrSuppression.isEmpty()) {
                sb.append(" | 说明:").append(noteOrSuppression);
            }
            return sb.toString();
        }
    }

    public static final class VendorScore {
        public final String vendor;
        public final int totalHalfPoints;
        public final int rawHalfPoints;
        public final boolean hasStrong;
        public final int independentGroupCount;
        public final List<EvidenceItem> items;
        public final Map<String, Integer> groupHalfPoints;

        public VendorScore(String vendor, int totalHalfPoints, int rawHalfPoints, boolean hasStrong,
                           int independentGroupCount, List<EvidenceItem> items,
                           Map<String, Integer> groupHalfPoints) {
            this.vendor = vendor;
            this.totalHalfPoints = totalHalfPoints;
            this.rawHalfPoints = rawHalfPoints;
            this.hasStrong = hasStrong;
            this.independentGroupCount = independentGroupCount;
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
            this.groupHalfPoints = Collections.unmodifiableMap(new LinkedHashMap<>(groupHalfPoints));
        }
    }

    public static final class ScoreBreakdown {
        public final String ruleVersion;
        public final String resolvedVendor;
        public final ConfidenceLevel confidence;
        public final String conflictSummary;
        public final List<VendorScore> candidates;
        public final List<EvidenceItem> winningEvidence;

        public ScoreBreakdown(String ruleVersion, String resolvedVendor, ConfidenceLevel confidence,
                              String conflictSummary, List<VendorScore> candidates,
                              List<EvidenceItem> winningEvidence) {
            this.ruleVersion = ruleVersion;
            this.resolvedVendor = resolvedVendor;
            this.confidence = confidence;
            this.conflictSummary = conflictSummary;
            this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
            this.winningEvidence = Collections.unmodifiableList(new ArrayList<>(winningEvidence));
        }

        public static ScoreBreakdown empty(String ruleVersion) {
            return new ScoreBreakdown(ruleVersion, null, ConfidenceLevel.UNKNOWN, null,
                    Collections.emptyList(), Collections.emptyList());
        }
    }

    public static final class CellRoleEntry {
        public final CellRole role;
        public final CellGroupType group;
        public final Integer sCellIndex;
        public final Integer arfcn;
        public final Integer pci;
        public final String vendor;
        public final ConfidenceLevel confidence;
        public final String dssState;
        public final List<String> evidence;

        public CellRoleEntry(CellRole role, CellGroupType group, Integer sCellIndex,
                             Integer arfcn, Integer pci, String vendor,
                             ConfidenceLevel confidence, String dssState, List<String> evidence) {
            this.role = role;
            this.group = group;
            this.sCellIndex = sCellIndex;
            this.arfcn = arfcn;
            this.pci = pci;
            this.vendor = vendor;
            this.confidence = confidence;
            this.dssState = dssState;
            this.evidence = evidence == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(evidence));
        }
    }
}
