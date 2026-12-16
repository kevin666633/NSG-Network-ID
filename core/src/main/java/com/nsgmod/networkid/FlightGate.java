package com.nsgmod.networkid;

import java.util.HashSet;
import java.util.Set;

/**
 * Pure-Java state machine enforcing airplane-mode re-attach and a 10-second signaling
 * collection window for live 5G NR vendor identification.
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
                    return "请关闭飞行模式，重新入网后等待10秒确认。";
                case WAIT_AIRPLANE:
                    return "请先开启再关闭飞行模式，重新入网后先按现有证据显示，10秒后确认。";
                case WAIT_CAMP:
                    return "正在等待手机重新驻留5G小区...";
                case COLLECTING:
                    return (hasNrVendor && hasSufficientNr)
                            ? "已按现有证据初步判断，" + remainingSeconds + " 秒后确认。"
                            : "正在采集飞行后信令，" + remainingSeconds + " 秒后确认。";
                case READY:
                    if (!hasSufficientNr) {
                        return hasTruncatedNr
                                ? "检测到部分5G信令被截断或不完整，暂不输出设备商结果，请检查NSG能否查看完整信令详情，或重新开关飞行模式后重试。"
                                : "当前5G信令不全，暂不输出设备商结果，请重新开关飞行模式后重试。";
                    }
                    return hasNrVendor ? null : "已等待10秒仍未匹配到设备商特征，可再次开关飞行模式重试。";
                case SWITCHED:
                    if (!hasNrVendor && hasTruncatedNr) {
                        return "提示：已切换基站且检测到部分信令被截断，暂未匹配到特征，请检查NSG信令详情是否完整并重新开关飞行模式。";
                    }
                    return hasNrVendor
                            ? "提示：已切换基站，结果不一定准确，请重新开关飞行模式。"
                            : "提示：已切换基站且暂未匹配到特征，请重新开关飞行模式。";
                case BYPASS:
                    if (!hasSufficientNr && hasTruncatedNr) {
                        return hasNrVendor
                                ? "检测到部分5G信令被截断或不完整，当前结果可能不准确，请检查NSG能否查看完整信令详情。"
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
    private long collectStart = -1L;
    private String collectCellKey;
    private final Set<String> readyCells = new HashSet<>();

    /**
     * Updates OS airplane-mode state. Returns {@code true} only on a transition
     * from OFF to ON (so callers can clear stale caches and record minScanKey).
     */
    boolean onAirplaneMode(boolean on, long now) {
        if (on == airplaneOn) return false;
        airplaneOn = on;
        if (on) {
            awaitingCamp = false;
            flightOffAt = -1L;
            collectStart = -1L;
            collectCellKey = null;
            readyCells.clear();
            return true;
        }
        awaitingCamp = true;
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
        flightOffAt = -1L;
        collectStart = -1L;
        collectCellKey = null;
        readyCells.clear();
    }

    Decision evaluate(String rat, String nrCellKey, boolean isReplay, long now) {
        if (isReplay || NetworkIdEngine.isLteMode(rat)
                || (!NetworkIdEngine.isNrSaMode(rat) && !NetworkIdEngine.isNrNsaMode(rat))) {
            return new Decision(State.BYPASS, 0, 0L);
        }
        if (airplaneOn) {
            return new Decision(State.AIRPLANE_ON, 0, 0L);
        }
        if (nrCellKey == null) {
            return new Decision(awaitingCamp ? State.WAIT_CAMP : State.WAIT_AIRPLANE, 0, 0L);
        }
        if (readyCells.contains(nrCellKey)) {
            return new Decision(State.READY, 0, 0L);
        }
        if (awaitingCamp) {
            if (flightOffAt >= 0L && now - flightOffAt <= CAMP_TIMEOUT_MS) {
                awaitingCamp = false;
                collectCellKey = nrCellKey;
                collectStart = now;
            } else {
                awaitingCamp = false;
                return new Decision(State.WAIT_AIRPLANE, 0, 0L);
            }
        }
        if (collectStart >= 0L) {
            if (!nrCellKey.equals(collectCellKey)) {
                if (now - collectStart < COLLECT_WINDOW_MS) {
                    collectCellKey = nrCellKey;
                    collectStart = now;
                } else {
                    if (collectCellKey != null) {
                        readyCells.add(collectCellKey);
                    }
                    collectStart = -1L;
                    collectCellKey = null;
                    return new Decision(State.SWITCHED, 0, 0L);
                }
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
        return new Decision(readyCells.isEmpty() ? State.WAIT_AIRPLANE : State.SWITCHED, 0, 0L);
    }
}
