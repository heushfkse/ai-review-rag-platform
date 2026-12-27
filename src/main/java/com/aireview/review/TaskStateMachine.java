package com.aireview.review;

import com.aireview.common.BizException;
import com.aireview.common.ErrorCode;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 显式状态机：只有下列流转是合法的，其余一律抛异常（防止 CAS 之外的野更新）。
 *
 * PENDING  -> RUNNING / FAILED / CANCELLED
 * RUNNING  -> SUCCESS / FAILED / TIMEOUT / CANCELLED
 * 终态     -> 无
 */
public final class TaskStateMachine {

    private static final Map<ReviewState, Set<ReviewState>> TRANSITIONS = new EnumMap<>(ReviewState.class);

    static {
        TRANSITIONS.put(ReviewState.PENDING, EnumSet.of(ReviewState.RUNNING, ReviewState.FAILED, ReviewState.CANCELLED));
        TRANSITIONS.put(ReviewState.RUNNING, EnumSet.of(ReviewState.SUCCESS, ReviewState.FAILED,
                ReviewState.TIMEOUT, ReviewState.CANCELLED));
        TRANSITIONS.put(ReviewState.SUCCESS, EnumSet.noneOf(ReviewState.class));
        TRANSITIONS.put(ReviewState.FAILED, EnumSet.noneOf(ReviewState.class));
        TRANSITIONS.put(ReviewState.TIMEOUT, EnumSet.noneOf(ReviewState.class));
        TRANSITIONS.put(ReviewState.CANCELLED, EnumSet.noneOf(ReviewState.class));
    }

    private TaskStateMachine() {
    }

    public static boolean canTransit(ReviewState from, ReviewState to) {
        if (from == null || to == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public static void assertTransition(ReviewState from, ReviewState to) {
        if (!canTransit(from, to)) {
            throw new BizException(ErrorCode.ILLEGAL_TRANSITION,
                    "非法状态流转: " + from + " -> " + to);
        }
    }
}
