package com.nsgmod.networkid;

import java.util.HashSet;
import java.util.Set;

/**
 * Pure-Java state machine managing live 5G NR collection windows, voluntary airplane-mode
 * transitions, and per-cell completeness evaluation without blocking valid live camping.
 */
final class FlightGate {
    static final long COLLECT_WINDOW_MS = 10_000L;
    static final long CAMP_TIMEOUT_MS = 60_000L;

    enum State {
        BYPASS,
        AIRPLANE_ON,
        WAIT_AIRPLANE,
        WAIT_CAMP,
        COLLECTING,
        READY,
        SWITCHED
    }

    static final class Decision {
        final State state;
        final int remainingSeconds;
        final long nextTickDelayMs;

        Decision(State state, int remainingSeconds, long nextTickDelayMs) {
            this.state = state;
            this.remainingSeconds = remainingSeconds;
            this.nextTickDelayMs = nextTickDelayMs;
        }

        boolean hideNrVendor(boolean hasSufficientNr) {
            switch (state) {
                case BYPASS:
                case SWITCHED:
                    return false;
                case COLLECTING:
                case READY:
                    return !hasSufficientNr;
                case AIRPLANE_ON:
                case WAIT_AIRPLANE:
                case WAIT_CAMP:
                default:
                    return true;
            }
        }

        String placeholder(boolean hasSufficientNr) {
            return placeholder(hasSufficientNr, false);
        }

        String placeholder(boolean hasSufficientNr, boolean hasTruncatedNr) {
            switch (state) {
                case AIRPLANE_ON:
                    return "飞行中,请关闭";
                case WAIT_AIRPLANE:
                    return "请开关飞行模式";
                case WAIT_CAMP:
                    return "等待5G入网";
                case COLLECTING:
                    return "采集中";
                case READY:
                    if (hasSufficientNr) return "未识别";
                    return hasTruncatedNr ? "信令截断" : "信令不全";
                case SWITCHED:
                    return hasTruncatedNr ? "信令截断" : "请开关飞行模式";
                case BYPASS:
                    return (!hasSufficientNr && hasTruncatedNr) ? "信令截断" : null;
                default:
                    return null;
            }
        }

        String vendorSuffix() {
            return state == State.COLLECTING ? "(" + remainingSeconds + "s后确认)" : null;
        }

        String detailNote(boolean hasNrVendor, boolean hasSufficientNr) {
            return detailNote(hasNrVendor, hasSufficientNr, false);
        }

        String detailNote(boolean hasNrVendor, boolean hasSufficientNr, boolean hasTruncatedNr) {
            switch (state) {
                case AIRPLANE_ON:
                    return "飞行模式已开启，关闭后将自动重新采集并等待10秒整合当前小区信令。";
                case WAIT_AIRPLANE:
                    return "当前缺少可靠驻留或信令上下文，可自愿开关一次飞行模式以触发重新入网采集。";
                case WAIT_CAMP:
                    return "正在等待手机完成飞行后重新驻留5G小区...";
                case COLLECTING:
                    return (hasNrVendor && hasSufficientNr)
                            ? "当前已有完整信令，按现有证据初步识别，" + remainingSeconds + " 秒后确认整合结果（后续新证据仍可修正）。"
                            : "正在采集当前5G小区完整信令，" + remainingSeconds + " 秒后确认（不主动修改网络或飞行状态）。";
                case READY:
                    if (!hasSufficientNr) {
                        return hasTruncatedNr
                                ? "检测到部分5G信令被截断或不完整，暂不输出设备商确认结果，请检查NSG详情完整度，必要时可自愿开关飞行模式重试。"
                                : "当前5G小区缺少必要入网/重配信令，暂不将弱推断作为确认结论；可等待新信令或自愿开关飞行模式重采。";
                    }
                    return hasNrVendor ? null : "当前小区信令已满足完整度但未匹配到已知厂商规则。";
                case SWITCHED:
                    if (!hasNrVendor && hasTruncatedNr) {
                        return "提示：已切换基站且检测到部分信令被截断，暂未匹配到特征。";
                    }
                    return hasNrVendor
                            ? "提示：已切换基站，结果已按新小区重新评估。"
                            : "提示：已切换基站且暂未匹配到特征，可等待信令或自愿开关飞行模式重采。";
                case BYPASS:
                    if (!hasSufficientNr && hasTruncatedNr) {
                        return hasNrVendor
                                ? "检测到部分5G信令被截断或不完整，当前结果仅供参考。"
                                : "检测到部分5G信令被截断或不完整，暂不输出设备商结果，请检查NSG能否查看完整信令详情。";
                    }
                    return null;
                default:
                    return null;
            }
        }
    }

    private boolean airplaneOn;
    private boolean awaitingCamp;
    private long flightOffAt = -1L;
    private String preFlightCellKey;
    private boolean sawCampClearedSinceFlightOff;
    private long collectStart = -1L;
    private String collectCellKey;
    private String lastEvaluatedCellKey;
    private final Set<String> readyCells = new HashSet<>();

    /**
     * Updates OS airplane-mode state. Returns {@code true} only on a transition from OFF to ON.
     */
    boolean onAirplaneMode(boolean on, long now) {
        if (on == airplaneOn) return false;
        airplaneOn = on;
        if (on) {
            preFlightCellKey = collectCellKey != null ? collectCellKey : lastEvaluatedCellKey;
            awaitingCamp = false;
            sawCampClearedSinceFlightOff = false;
            flightOffAt = -1L;
            collectStart = -1L;
            collectCellKey = null;
            readyCells.clear();
            return true;
        }
        awaitingCamp = true;
        sawCampClearedSinceFlightOff = (preFlightCellKey == null);
        flightOffAt = now;
        return false;
    }

    boolean isAwaitingCamp() {
        return awaitingCamp;
    }

    boolean isCollecting() {
        return collectStart >= 0L;
    }

    void reset() {
        awaitingCamp = false;
        sawCampClearedSinceFlightOff = false;
        preFlightCellKey = null;
        flightOffAt = -1L;
        collectStart = -1L;
        collectCellKey = null;
        lastEvaluatedCellKey = null;
        readyCells.clear();
    }

    Decision evaluate(String rat, String nrCellKey, boolean isReplay, long now) {
        return evaluate(rat, nrCellKey, isReplay, now, false);
    }

    Decision evaluate(String rat, String nrCellKey, boolean isReplay, long now, boolean hasPostFlightSignal) {
        if (isReplay || NetworkIdEngine.isLteMode(rat)
                || (!NetworkIdEngine.isNrSaMode(rat) && !NetworkIdEngine.isNrNsaMode(rat))) {
            return new Decision(State.BYPASS, 0, 0L);
        }
        if (airplaneOn) {
            return new Decision(State.AIRPLANE_ON, 0, 0L);
        }
        if (nrCellKey == null) {
            if (awaitingCamp) sawCampClearedSinceFlightOff = true;
            return new Decision(awaitingCamp ? State.WAIT_CAMP : State.WAIT_AIRPLANE, 0, 0L);
        }
        lastEvaluatedCellKey = nrCellKey;

        if (awaitingCamp) {
            boolean residualUnconfirmed = preFlightCellKey != null
                    && preFlightCellKey.equals(nrCellKey)
                    && !sawCampClearedSinceFlightOff
                    && !hasPostFlightSignal;
            if (residualUnconfirmed) {
                return new Decision(State.WAIT_CAMP, 0, 500L);
            }
            awaitingCamp = false;
            preFlightCellKey = null;
            sawCampClearedSinceFlightOff = false;
            collectCellKey = nrCellKey;
            collectStart = now;
        }

        if (readyCells.contains(nrCellKey)) {
            return new Decision(State.READY, 0, 0L);
        }

        if (collectStart < 0L) {
            // Live NR camp without forced airplane block: start 10s integration window directly
            collectCellKey = nrCellKey;
            collectStart = now;
        } else if (!nrCellKey.equals(collectCellKey)) {
            // Switched to a new NR cell -> independently start fresh integration window for the new cell
            if (now - collectStart >= COLLECT_WINDOW_MS && collectCellKey != null) {
                readyCells.add(collectCellKey);
            }
            collectCellKey = nrCellKey;
            collectStart = now;
        }

        long elapsed = now - collectStart;
        if (elapsed >= COLLECT_WINDOW_MS) {
            readyCells.add(nrCellKey);
            collectStart = -1L;
            collectCellKey = null;
            return new Decision(State.READY, 0, 0L);
        }
        long rem = COLLECT_WINDOW_MS - elapsed;
        int sec = Math.max(1, Math.min(10, (int) ((rem + 999L) / 1000L)));
        long delay = Math.min(rem, 1000L);
        return new Decision(State.COLLECTING, sec, delay);
    }
}
